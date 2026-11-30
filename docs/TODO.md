# TODO

Work on **Maistro** that is known about and not done. Distinct from
[framework-notes.md](framework-notes.md), which is about the framework rather than about this application —
if the fix belongs upstream, it goes there instead.

Keep an entry short enough that it does not need editing, and delete it when it is done rather than ticking it.
The design is [design.md](design.md), whose *Milestones* are the longer list this is drawn from. The window's
layout and look are in [gui-design-guide.md](gui-design-guide.md).

## Next

- [ ] Sessions, slice 7b ([sessions.md](sessions.md)): the fork turned off per session, kept with the conversation, and
      run on demand from the window; then the Sessions milestone's retrospective.
- [ ] When the fork runs: after every turn it about doubles a short conversation's cost (sessions.md, *What it
      costs*). Try running it only at rest, or every few turns, and measure what is missed.
- [ ] In the context pane's narrow column a list's items wrap to many lines beside their three icons: show the edit
      and remove icons only for the item in focus, or put them on a row of their own.
- [ ] Give a strand the session data again after Claude Code compacts its conversation, as after a `--resume`
      ([sessions.md](sessions.md), *How the main agent uses it*): the compaction is not seen yet.
- [ ] Session data in the window: move an item or a heading by hand, and undo a change from the log (`data.jsonl`
      keeps every one). Until undo, a heading is removed only once it is empty.
- [ ] With agent-tools.md slice 2 (the journal): `Assets.writable()`, the working folder and the session's folder
      assets, as the only places the mutating tools write ([sessions.md](sessions.md), slice 5).
- [ ] See a real Claude Code call `add_asset` and offer "Allow working in <dir>": the check plays both through
      `fake-claude-assets.cmd`, so the CLI's own wording of the offer and its tool names are taken on trust.
- [ ] The list (Ctrl+O) calls a conversation run by an in-process host (`--host=local`) paused: such a host writes no
      lock file, and publishing one would offer windows in other processes an address they cannot dial.
- [ ] A long agent activity in the status line runs into the message beside it
      (`agent: waiting for you: Bash Opening the conversation…`): the slot has a minimum width and no gap.
- [ ] See a host's notice of an ask as a toast, and click it for real: a check posts the click to the icon's window.
- [ ] See a host's Open in Maistro bring the running window to the front from a real click. In the check the choice
      is a posted message and the window a cloaked background run, so `Tray.raise` is refused there.
- [ ] A host's icon on Linux (a StatusNotifierItem over D-Bus) and macOS (an NSStatusItem): `LinuxTray` and
      `MacosTray` show nothing yet.
- [ ] Stop has a chord (Ctrl+Shift+Q) and the icon's menu, and no button in the window; the design canvas places one.
- [ ] See a session host on Linux. On Windows both the JVM run and the native image have been seen (the hop, the
      socket, the icon and Stop from it, 2026-11-29); `LinuxDetacher` and `MacosDetacher` are untested, and macOS has
      no `setsid`, so a terminal's hang-up reaches its host.
- [ ] Signing in (guide, *Signing in*), after the status check, card, mid-session expiry and the card's Sign in: the
      account in Settings with Sign out. Also find out whether a CLI already running picks up a sign-in made after it
      started: the message kept on `authentication_failed` goes back to the same process.
- [ ] See the card's Sign in with the real CLI and a real browser, and SSO and a Console account at all. Only the
      stand-in (`signin-browser.txt`) has been driven; the real `auth login` was run once by hand from a terminal.
- [ ] The scripts assume the conversation pane is up, but the panes come back as the last run left them, and a run
      that hid the conversation makes every script fail at `click composer`. A launch option, or the scripts showing
      it, would make them independent of the last run. The same goes for the session host: a script run without
      `--host=local` attaches to a host an earlier run on the same stand-in left behind, for ten minutes.

- [ ] Agent tools, slice 2 of the tools foundation (agent-tools.md): `Journal`, then `write`, `edit`, `undo`,
      `history`, through the permission prompt. Waits for sessions: the journal lives in the session host's folder.
      Its plan, proposed 2026-11-23, still stands otherwise: ops attributed to the strand that made them, missing
      parents made and journalled, a uniform file's line endings kept, changes confined to the working folder and
      the session's folder assets, nothing written inside `.git`.
- [ ] A structured tool result shows in the transcript as its raw JSON, cut off: the CLI hands back the
      `structuredContent` as the result's text (`real-mcp-structured-call.jsonl`), not the summary line beside it.
      The row should show the summary, which Maistro made and can keep by tool-use id.
- [ ] The relay is told Maistro's servers (`RELAY_MCP_SERVERS`, default `maistro,maistro-fs`), since `cmd` does not
      pass it `--mcp-config`. A new server means a new default there.
- [ ] The relay ends an interrupted turn as `error_during_execution`, a guess: record what a logged-in CLI sends.
- [ ] See a real reply drawn on the map. The pipeline is tested headless, and seen end to end only as far as the
      CLI's "Not logged in": the desktop app's bundled `claude.exe` needs `claude auth login` once.
- [ ] Record a real `can_use_tool` request from a logged-in run into `src/test/resources/agent/` and test the
      parser on it, and see the CLI apply an `updatedPermissions` answer and stop asking. Both shapes are the Agent
      SDK's documented ones and have not been seen from this CLI yet.
- [ ] Permissions, the rest: per-app trust (guide, gap 3), a reason typed with a Deny, and a view of the standing
      rules already set up (they live in Claude Code's settings files).
- [ ] Conversations, later: delete, rename, search, and Claude Code sessions started outside Maistro. A click on a
      row resumes through `onRowClicked`, which no script exercises yet (`resume.txt` uses Enter): rows are
      landmarked by id, which a script cannot know in advance.
- [ ] See the session host save a conversation left mid-turn as it ends (`Keeper.close`, from its idle end or a
      shutdown signal). It is unit-tested; no check ends a host mid-turn yet.

## Later

- [ ] Decide on [continuity.md](continuity.md): graded, anchored summaries, a verbatim archive with
      `maistro-history`, and rolling sessions instead of the CLI's compaction. Proposed 2026-11-29; its benchmark
      decides whether it is on by default.
- [ ] The predictive composer: multiline, ghost text, Tab to accept; then the daydreaming candidates (guide).
- [ ] Live app panes and the action timeline: `ottermate` runs as typed steps with their frames (guide, gaps 1-2).
- [ ] The context stream's KV cache, vector index and session graph sections are placeholders saying so.
- [ ] Hiding the map leaves the conversation at its fixed width with empty space beside it.
- [ ] Automation coverage: `src/test/ottermate/map-focus.txt` is the one checked-in script. Nothing runs it from
      `mvn`, and its stand-in CLI is a `.cmd`, so it is Windows-only.
