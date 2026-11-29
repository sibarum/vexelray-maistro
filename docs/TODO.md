# TODO

Work on **Maistro** that is known about and not done. Distinct from
[framework-notes.md](framework-notes.md), which is about the framework rather than about this application —
if the fix belongs upstream, it goes there instead.

Keep an entry short enough that it does not need editing, and delete it when it is done rather than ticking it.
The design is [design.md](design.md), whose *Milestones* are the longer list this is drawn from. The window's
layout and look are in [gui-design-guide.md](gui-design-guide.md).

## Next

- [ ] Sessions, slice 2b ([sessions.md](sessions.md)): the archive moves into the host (saved conversations become
      session folders), and the host's event log, kept whole since the last new conversation, needs a snapshot to
      start a late client from rather than every text delta since. Until then a host that ends itself after ten
      idle minutes keeps nothing the window did not already save.
- [ ] The window blocks before it opens while a new session host starts (about half a second on a JVM, up to
      `RemoteHost.START_WAIT`), and a window that loses its host only says so on the status line. Both go with
      slice 3's *starting* and *paused* states. A host that cannot be started falls back into the window's process.
- [ ] See a session host started from the native image, and on Linux. Only the JVM run on Windows has been seen;
      `LinuxDetacher` and `MacosDetacher` are untested, and macOS has no `setsid`, so a terminal's hang-up reaches
      its host.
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
- [ ] See `Archive.close()` save a conversation left mid-turn in a real shutdown. It is unit-tested, but a script
      cannot close the window (framework-notes FN-7).

## Later

- [ ] The predictive composer: multiline, ghost text, Tab to accept; then the daydreaming candidates (guide).
- [ ] Live app panes and the action timeline: `ottermate` runs as typed steps with their frames (guide, gaps 1-2).
- [ ] The context stream's KV cache, vector index and session graph sections are placeholders saying so.
- [ ] Hiding the map leaves the conversation at its fixed width with empty space beside it.
- [ ] Automation coverage: `src/test/ottermate/map-focus.txt` is the one checked-in script. Nothing runs it from
      `mvn`, and its stand-in CLI is a `.cmd`, so it is Windows-only.
