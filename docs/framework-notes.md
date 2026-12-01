# Framework notes

Findings about VexelRay, vexelray-gui, Kronometer, tactroller and atchung that came out of building
**Maistro** — things the framework does not have, does not document, or does in a way that cost time to
discover.

**Why this file exists.** An application built on a framework is the only place its gaps are visible, and they
are visible exactly once: at the moment they are worked around. A workaround with no note beside it becomes a
piece of application code nobody can tell from a design decision, and the framework never hears about it. So
the rule is to write the note *when the workaround is written*, not in a retrospective, and to write down what
was measured rather than what was assumed.

**Before writing a workaround, ask whether it is a component.** If the answer is "every project on this
framework will write these same four calls" — that is a finding, and the fix belongs upstream. Say so here
with that framing, so the [retrospective](retrospective.md) at the end of the milestone has a candidate rather than a
complaint.

## How to write one

    ## FN-1 · One line saying what is missing 🔬
    
    What was wanted, what the framework offers instead, and what was done about it.
    Then: what it costs, and what the framework could do about it.

The markers are a filter, not decoration:

| | |
| --- | --- |
| 🔬 | a framework gap — something upstream could fix |
| 💡 | an idea, not yet a finding |
| 📋 | carried over: needs re-verifying against a newer build before it is repeated |

## Findings

## FN-1 · A `Picture` has no regions a click or a script can land on 🔬

The mind map is drawn as one `Picture`, and a node in it had to be clickable, and clickable *by name*, because
`ottermate` targets nodes, not coordinates. A `Sketch` mark has a `tag`, but it only reaches SVG as a CSS class; it
is not hit-tested and not in the semantic snapshot. So `MapPane` floats one transparent `box()` over each drawn
node, gives it a hidden label for its name (as `IconButton` does), a role and a landmark, and keeps the boxes in step
with the drawing by hand: made, moved and dropped as the graph changes.

What it costs: about 50 lines of bookkeeping that every application drawing a graph, a chart or a canvas would write
again, and two copies of every node's geometry that are kept in agreement only by computing both from the same
numbers. What the framework could do: let a `Sketch` mark carry an id, and make each id'd mark a hit region with a
name and a landmark in the semantic snapshot, so `gui.onClick(stage, e -> ...)` hands back the mark's id.

## FN-2 · Placing a node at a pixel position you measured is not documented 🔬

`Length` has no pixel unit, on purpose, and its javadoc says why. But a layout read back from `onResizeUi` is in
pixels, and nothing says how to put a node *there*. The answer is `floatAt(Length.percent(100 * x / parentWidthPx),
...)`, because a float's percent is of the parent's border box, with a size in percent of the parent's content. That
holds only if the parent has no padding, so `MapPane` adds an unpadded layer for the purpose. Took reading
`Length`, `floatAt` and `NodeLayout` together to find.

What the framework could do: one sentence and a snippet on `floatAt` ("to place a node at a point you measured..."),
or `Length.fraction(px, ofPx)` with the same meaning, named so it cannot be mistaken for a pixel unit.

## FN-3 · `ottermate await` is bounded at 30 s, with no way to say longer 🔬

An agent's reply can take a minute. `await status.agent idle` gives up at 30 s and stops the script; the
guide's `--timeout` bounds a whole command answering, not an `await`. The only workaround is to write the `await`
several times under `--keep-going`, which also stops the script stopping on real failures.

What the framework could do: `await <landmark> <text> within 120s`, or an `--await-timeout` option.

Its other half: `await` can only wait for a name to *contain* something, never for it to stop, or for a node to go.
After the composer's ✕, `src/test/ottermate/map-focus.txt` can only `find` and leave a person to read the answer,
because a check that the chip went would need `await composer.from !from` or `await-gone composer.from`.

## FN-4 · Stale worktrees inside the stack's checkouts double every search hit 🔬

`vexelray-gui/.claude/worktrees/` holds two full copies of the repository and `vexelray-framework/.claude/worktrees/`
one. They are git-ignored, so `git status` is clean, but a grep of the stack (the way to learn its API, per
`CLAUDE.md`) returns each class two or three times, from different branches, and it is not obvious which is real.

What could be done: remove worktrees that are finished, or say in each stack repo's `CLAUDE.md` to search with
`--glob '!.claude/**'`.

## FN-5 · Nothing shows a populated application without its real back end 💡

For Maistro this was the logged-in CLI. The first look at the map needed a stand-in CLI and a recorded turn
(`src/test/ottermate/`). Every application on the framework that talks to something outside itself will need the
same. A template convention could make it one of the first things written: a `replay` folder and a documented
`--<backend>=<stand-in>` switch.


## FN-6 · `Node.children(...)` appends, and reads like a setter 🔬

`row.children(a, b)` posts an `Insert` per child, at the end. It does not replace the row's children. Every
builder-style API this resembles replaces, and so did both places Maistro rebuilt a row with it: a turn's chips
(`ConversationPane`) and the map's click boxes after a carve (`MapPane`). Both bugs were silent until two rebuilds
happened before a frame. A tool turn then showed `allowed allowed`. Fixed here by calling `remove()` on each old
child first.

What it costs: a bug that every application writing "redraw this row from the model" hits, and that looks right in
every test that only builds once. What the framework could do: rename it `append(Node...)` and add a
`replaceChildren(Node...)` that does what the name says. At the least, say "appends" in its javadoc, which is
empty.

## FN-7 · A script cannot close the application, so shutdown is never checked 🔬

Maistro saves the conversation as it closes (`Archive.close()`), and there is no way to see that happen under
`ottermate`. At the end of a script `ottermate` kills the process: the log stops at `connection 1 closed`, with no
shutdown in it. The title bar's minimise, maximise and close controls are not in the automation tree (`tree` lists
only the title and the two instrument icons), so there is nothing to `click`, and `key ALT+F4` arrives as a key and
closes nothing. The save on close is unit-tested, and the framework's promise to close `AutoCloseable` parts is
taken on trust.

What it costs: every application's shutdown path (saving, flushing, closing a child process) goes untested end to
end. What the framework could do: put the window controls in the tree with landmarks (`window.close`), or give
`ottermate` a `close` verb that asks the window to close as a person would, then waits for the process to exit and
reports its exit code.

## FN-8 · No quick-pick: choosing one item from a list is built from parts 🔬

Ctrl+O wanted the usual "pick a recent one" list: open on a key, the newest selected, Enter or a click to choose,
Escape to dismiss. The framework has the parts (`ListView` with `onActivate`, `onRowClicked` and a
`SelectionModel`), but no widget that is the whole thing. `Modal` takes only buttons, and the framework's
`Dialogs` are native file dialogs. So `ConversationPane` puts a `ListView` in the transcript's place, selects the
first row by hand, moves the keyboard into it, and routes Escape through the application's global claim. That is
about 60 lines, and every application with "recent files", "switch to" or "run command" will write them again.

What the framework could do: a `QuickPick<T>` (or `Palette`) taking items, a label function and a chosen callback.
It would float over the window, filter as you type, and close itself on Escape or a choice.

## FN-9 · A tooltip left standing after the pointer only passed through 💡

Seen once, in `target/always-asking.png` (the `always-allow.txt` run): the rail's "Mind map (Ctrl+2)" tooltip is up
and covers the tool's command, though the pointer's last stop was the composer. `ottermate` travels the pointer to
each target, and the line from the window's corner to the composer crosses that icon, so a tooltip seems to open
from a pass and not close when the pointer leaves. Not reproduced on purpose; the other dozen runs show none.
Worth checking whether a tip that opens mid-travel is closed on the next pointer move. It is the one thing in this
application that appears on hover, and only the framework's tips do.

## FN-10 · `Sketch` draws only solid lines 🔬

A branch's staged links are drawn dashed, so they read as not yet part of the map. `Sketch` has `line` and
`polyline`, both solid, and nothing for a dash pattern, so `MapPane.dashed` lays dash after dash along the line
itself. It costs a mark per dash, and the dashes restart at each end rather than flowing along a path.

What the framework could do: a `dash(double on, double off)` state on `Sketch`, like `tag`, applied to the lines
and outlines drawn after it, and passed through to SVG as `stroke-dasharray`.

## FN-11 · A screenshot over the automation socket is a file in the other process, half-written when `ok` 🔬

Maistro's `shot` tool hands the agent a picture of another application's window. The socket's `shot <path>` has
the *application* write a PNG wherever the path says and answer `ok <path> <n> bytes`; there is no verb that sends
the picture back on the connection. So `AppTools.shot` makes a file name under Maistro's own home, sends it with
forward slashes (the other process resolves it), reads the file, and deletes it. That is a disk round trip, a folder
both processes must be able to write, and a path that has to mean the same thing to both: it would not survive the
application being on another machine or in a sandbox.

`ok` also comes as soon as the file has *any* bytes (`Automation.shot` polls `target.length() > 0`), so the reader
can catch it mid-write. `AppTools.complete` waits up to 2 s for the file to end in a PNG's `IEND` chunk before
taking it. A reader that skipped that would hand the agent a truncated picture as a real one.

A smaller seam, seen in the same work: the client is split over two modules. `AutomationClient` is in
`vexelray-gui-automation-cli`, while the list of running applications (`Discovery.live()`) is public only in the
server module, `vexelray-gui-automation`; the CLI's own copy is package-private. A client in another JVM needs both.

What the framework could do: a `shot -` (or `shot base64`) that answers with the PNG on the wire, framed like any
other reply; and `ok` from the file-writing form only once the file is closed (write to a temporary name, then
move). Then the reading side needs neither the shared folder nor the wait.

## FN-12 · elektro-Q has no starter, so an application wires its own conduits 🔬

Sessions (docs/sessions.md, slice 1) put the agents behind a session host that the window talks to only through typed
messages over elektro-Q. The framework ruled on 2026-11-16 that an extension is a component in a starter
(vexelray-framework, TODO.md, *the extension seam*), and there is no starter for elektro-Q. So Maistro wires it by
hand: `Recipes.host` starts a `DefaultConduit` on the in-VM transport (`HostServer.start`), `Recipes.client` dials
it (`Client.connect`), each waits on `start()` with its own five-second limit and turns a failure into an
`ElektroException`, and both are `AutoCloseable` so the framework closes them. The registry (`Wire.registry()`) is
built by hand from the generated intrabuf codecs, as `vexelray-gui-inspector-link`'s `Wire` does: the second copy of
the same twenty lines in the stack.

Two smaller seams in the same work. The in-VM transport's endpoints are names in a process-wide switch, so two
trees built in one test run would meet unless each picks a name of its own: `Recipes.host` appends a random UUID.
And a recipe may not return a concrete public class from another package, which is right, but it means the host is
reached through an interface (`SessionHost`) written only to satisfy the processor until slice 2 gives it a second
implementation.

What it costs: every application that talks to another process writes the conduit's start, timeout, close and
registry, and picks endpoint names, by hand; none of it is checked at compile time.

What the framework could do: an elektro-Q starter. A `@Provides` method returning a `MessageRegistry` (or the
generated registrar) and an annotated endpoint, from which the wiring builds the conduit, starts it in its phase,
closes it in order, and names in-VM endpoints per application instance.

## FN-13 · A process that is not an automation socket has no discovery file to write 🔬

The session host (docs/sessions.md, slice 2) is a process of its own that a window must find: where it listens, and
whether it is still running. The stack has solved exactly this for the automation sockets (vexelray-gui-automation,
`Discovery`): a `key=value` file written beside its name and moved over it, and a companion `.lock` file held with a
`FileChannel.tryLock` for the life of the process, so liveness is the operating system's word and immune to pid
reuse. But `Discovery.publish` is package-private and its facts are fixed to `port` and the automation protocol, and
its folder is `~/.vexelray/automation`. So Maistro copies the rule into `host/HostDiscovery` (about 150 lines: the
atomic write, the lock, the stale-file sweep, the reader), with `endpoint` and the host's launch as its facts, in the
session's own folder. ottermate keeps a third copy of the reader, for its own reasons.

Measured on the way: Windows lets go of an ended process's file lock a moment after the process has exited, not at
once ("depending upon available system resources", `LockFileEx`), so a reader asked straight after a kill still sees
the host as live. `SessionProcessTest` waits for it.

A second, smaller gap beside it: elektro-Q's `UdsTransport` does not check the `AF_UNIX` path length, so a path that
is too long fails at bind with a platform error. `InspectorLink` measures it (106 characters on Windows) and falls
back to loopback TCP; `host/Endpoint` copies that constant and that fallback. A session folder under a project's
`target/` is already past it, so the fallback is not an edge case.

What it costs: every process that wants to be found writes the same file, lock and sweep, and gets the Windows lock
timing wrong once.

What the framework could do: make the discovery writer a public component, `Discovery.publish(folder, base, facts)`
with the reader beside it, of which the automation socket is one user; and give elektro-Q's UDS transport a
`fits(Path)` with the measured limit, or the TCP fallback itself.

## FN-14 · How this process was started is known to the framework, behind the `Shell` 🔬

The session host is the same program as the window, started with `--session-host`, so the window needs the command
that starts this program: the native image's executable, or `java` with this JVM's options, class path and main
class. The framework works that out for a restart (`Relaunch.current`), but it is package-private and reached only
through `Shell.relaunch()`, and no part may take the `Shell` (the processor refuses it). So `host/HostCommand` copies
`Relaunch.current`'s rule (sixty lines: the native-image check, the input arguments, the module or class path, the main
class from `sun.java.command`).

What it costs: two copies of a rule with edge cases (a jar with a space in its path, a module), which will drift.

What the framework could do: a `@Provides`-able `Relaunch`, or a public `Relaunch.current(List<String>)`, so a part
can start this program again with other arguments without taking the `Shell`.

## FN-15 · No launcher for a process that outlives the one that starts it 🔬

The session host must keep running when the window ends, however it ends. Two things end children with their
parent, and `ProcessBuilder` can avoid neither: a job object on Windows (a terminal, an IDE or a service may run the
window inside one that kills on close), and a whole-tree kill, which is how `ottermate` ends a run
(`process.descendants()` first, then the process). Nothing in the stack starts a process `CREATE_BREAKAWAY_FROM_JOB`
or in a session of its own; `Relaunch.start` and ottermate's `Launch.detached` are plain children.

So Maistro adds a `Detacher` SPI (`vexelray-maistro-api`), answered by each OS module: `CreateProcessW` through the
foreign function API on Windows, with `CREATE_BREAKAWAY_FROM_JOB | DETACHED_PROCESS | CREATE_NEW_PROCESS_GROUP`
(`ConPty`'s call, in vex-suite-common, without the pseudoconsole), falling back to inside the job when the job
forbids breaking away; `setsid(1)` on Linux; a plain start on macOS. And because the window's own children die with
it in a tree kill, the window never starts the host directly: it starts a short-lived *hop* (the same program with
`--hop`), which starts the host detached and exits, leaving the host with no parent in the window's tree. That is
the double fork, by hand, on every OS.

What it costs: an OS-module SPI, a hand-written Windows command-line quoter (`WindowsCommandLine`), native-image
metadata for two downcalls, and a second JVM start for the hop when not native.

What the framework could do: a `Detached.start(command, cwd)` in vexelray-os, which does the hop and the
per-OS detach, for every application that starts a helper meant to outlive it (an update installer, a tray
companion, a background service).

## FN-16 · No notification-area icon for a process without a window 🔬

A session host (docs/sessions.md, slice 3c) has no window, and needs an icon: the conversation's title on it, and Open
in Maistro and Stop in its menu, so a person can see and end work that goes on with no window open. vexelray-os has a
tray, `Win32Tray`, but it is package-private, created only by `Win32Window` when the first background window opens,
and its menu is `BackgroundRun`'s (with Exit Program always last). Its Win32 wrappers (`User32`, `Shell32`, `Ffi`) are
not public either. So Maistro writes its own: a `Tray` SPI in `vexelray-maistro-api`, and `WindowsTray` in
`vexelray-maistro-windows`, about 330 lines of `RegisterClassExW`, `CreateWindowExW`, a message loop on a platform
thread of its own, `Shell_NotifyIconW`, `TrackPopupMenu`, `LoadImageW`, the window procedure as an upcall, and the
native-image metadata for all of it. Linux and macOS show nothing (`LinuxTray`, `MacosTray`).

Measured on the way: a posted `WM_COMMAND` to the icon's hidden window runs a menu item exactly as choosing it does,
which is how a check reaches a menu `ottermate` cannot (`TrayClick.java`); and a process ended by `TerminateProcess`
(`ProcessHandle.destroy` on Windows) runs no shutdown hook, so its icon stays until the pointer passes over it. Tests
that start a host stop it as a window would.

What it costs: a second Win32 tray in the stack, which will drift from the first (Explorer restarts, high-DPI icons,
balloon notices), and no icon at all off Windows.

What the framework could do: a public tray in vexelray-os, `Tray.show(name, icon, tooltip, items)` with a handle to
change the tooltip and close it, independent of any window and of `BackgroundRun`, with the Linux (StatusNotifierItem)
and macOS (NSStatusItem) answers beside the Windows one; `Win32Tray` would be its first user.

## FN-17 · A window cannot bring itself to the front, and a second launch is not told to the first 🔬

A session host's icon's Open in Maistro (docs/sessions.md, slice 4a) must show a conversation in the window already
running, and bring it to the front. Two pieces were missing.

The first is a channel to a running window. The framework has none: a second launch of an application starts a second
window, and the automation socket is off unless asked for, and is for driving the window, not for the application's
own messages. So Maistro gives each window an inbox of its own: a framework source (`ListenForHosts`) holding an
elektro-Q conduit on a socket in `~/.maistro/windows/<pid>/`, found by the discovery files the hosts already use
(`HostDiscovery.WINDOW`), hearing one message, `Inbox.Show`.

The second is raising the window. `NativeWindow.focus()` does it, and `GuiApp.window()` returns it, but nothing a
recipe or a view is given reaches either: no part may take the `Shell`, and `Gui` does not expose its window. And
Windows gives the foreground only to the process the person last worked in, which at that moment is the host whose
menu they chose from, not the window. So the host raises it (`Tray.raise(pid)`: `FindWindowExW` to the process's
visible top-level window, `ShowWindow(SW_RESTORE)` if minimized, `SetForegroundWindow`), which is right for Windows'
rule and wrong for the stack's layering.

What it costs: an application's own socket, discovery files and wire to tell its running window something, and
Win32 calls in another process to raise it.

What the framework could do: a single-instance seam, where a second launch's arguments reach the running instance as
a message (as `Relaunch` reaches a new one), and `focus()` on the main window reachable from a part, so a window
raises itself when the process that has the foreground lets it (`AllowSetForegroundWindow`).

## FN-18 · `click` on a field below a scroller's fold answered `ok 0,0` and pressed nothing 🔬

`compact-setting.txt` clicks the SESSION section's "compacts at" field (`context.compact`), which sits below the
fold of the context pane's vertical scroller. The guide (ottermate.md, *Find something, and go to it*) says `click`
reveals a scrolled-away target before it presses. Of two runs that clicked it so, one, straight after a turn ended,
answered `ok 0,0`: nothing was focused, the typed `seventy` and Enter went nowhere, and the next `await` timed out. The script now says `go context.compact` and `settle` before each
`click`, which landed at `1323,863` both times. Measured on 2026-11-30, vexelray-gui as checked out then.

What it costs: a script that clicks below a fold passes or fails by timing, and the failure points at the `await`
after it, not at the click. What the framework could do: have `click` answer `err` when the point it would press is
outside every window (0,0 is the frame's corner, not the field), and reveal as `go` does before it takes the point.

## FN-19 · A dropped menu's lines have no role, so a script can name them only by their words 🔬

The context pane's list rows moved their Edit, Rename and Remove into an `IconButton.menu`. In `data.txt`, after
`click data.2.2.more`, `find Edit` lists the dropped line as `324 - "Edit"`: a role of `-`. So the script says
`click "Edit"` and `click "Remove"`, which would also match any other node of that exact name on screen, rather than
`menuitem "Remove"` (ottermate.md, *Find something, and go to it*: `button "Save"` adds the role). It worked here
because nothing else on screen is named exactly so. Measured on 2026-12-01.

What the framework could do: give a `ContextMenu`'s lines the role `menuitem`, and the dropped menu `menu`, as a
button's node has `button`, so a selector can say which kind of thing it means.
