# Retrospective

What each milestone of **Maistro** showed when it was read back: the shapes in
[framework-notes.md](framework-notes.md) since the last one, what would stop each, what went wrong in how the work
was done, and what to keep. The notes are written one at a time, as each workaround is written. This file is the pass
over them, and it is where the framework takes its proposals from.

**When.** At the end of every milestone, before the next one starts, and always before a rebuild or an archive. A
milestone with no new findings gets one line saying so. The framework's `docs/developers/retrospective.md` has the
reasons and the full method.

**Never delete a section.** Newest milestone first. A rebuild carries this file over.

## How to write one

    ## Milestone name · 2026-10-22
    
    The count: N findings (FN-a to FN-b), how many of them architectural.
    
    ### The shapes
    | | The promise | What happened | How it looked |
    
    ### What would stop each
    1. One structural change per shape, numbered so a plan can cite it.
    
    ### My own mistakes
    What was trusted, what it turned out to be, and the rule that covers it.
    
    ### What to keep exactly as it is
    What carried the milestone, and why.

## Milestones

## Sessions · 2026-11-30

The count: 6 findings (FN-12 to FN-17), all six architectural. FN-1 to FN-11 came before this milestone and were
never read back in a section of their own; they are not counted here.

The milestone (docs/sessions.md, slices 1 to 7b): the agents moved out of the window into a session host per
conversation, first in the window's process and then in a process of its own that outlives it, with an icon, Stop
and Resume, a window that a host can switch, and then assets, session data and the fork that keeps the data current.

### The shapes

| | The promise | What happened | How it looked |
| --- | --- | --- | --- |
| A | The stack's components are the application's to use | Discovery files (FN-13), how this program was started (FN-14), the tray (FN-16) and raising a window (FN-17) all exist in the stack, package-private or behind the `Shell` | Several hundred lines (about 150 for discovery, 60 for the command, 330 for the tray) copied from the stack into `host/` and `vexelray-maistro-windows`, each copy a rule with edge cases that will drift |
| B | An extension is a component in a starter | elektro-Q has no starter (FN-12) | Conduits started, timed out, closed and named by hand in recipes, and a registry built from the generated codecs, the second copy in the stack |
| C | The OS layer covers what an application needs of the OS | Nothing starts a process that outlives its starter (FN-15), and a second launch cannot reach the first (FN-17) | An OS-module SPI, the double fork by hand, a Win32 command-line quoter, and a socket and wire of Maistro's own to tell its window something |

### What would stop each

1. **A**: a rule for the stack: a component that a framework module uses for itself and that an application would
   need too (discovery, relaunch, tray, focus) is public from the start, with its first user inside the stack. Then
   FN-13, FN-14, FN-16 and FN-17's second half are a call each.
2. **B**: an elektro-Q starter: a `@Provides` registry and endpoint, the conduit started and closed in its phase, in-VM
   endpoint names per instance.
3. **C**: in vexelray-os, `Detached.start(command, cwd)` (the hop and the per-OS detach), and a single-instance seam
   that hands a second launch's arguments to the running instance.

### My own mistakes

- **The keeper's "nothing changed" check left out a part of the state** (5a): `Keeper.unchanged` compared everything a
  save then kept but the assets, so a change to them alone was never written. Caught by a check, not by a test.
  Rule: a save check is written from the saved record's fields, every one, and each new field gets a test that changes
  only it (7b's switch got `theListsSwitchIsWrittenEachTimeItMoves` for that reason).
- **Scripts that typed before the field had focus, or ended before the last message arrived.** `ottermate` scripts
  passed while what they typed went nowhere, or stopped before the briefed message reached the stand-in. Rule: a
  script awaits the effect of each step (`await transcript Noted.`), never just the step.
- **Shell edits that wrote `\n` into Java strings as real line breaks**, several times, and heredocs that would not
  parse. Rule: edits go through the editor tools or a small program reading its replacements from a file; never
  inline Perl or Python in the shell here (there is no Python on this machine at all).
- **I wrote the fork into the design with `--tools ""` without thinking about the prompt cache.** The cache holds the
  start of a request, its system prompt and tools; a fork with other tools reads the whole conversation afresh.
  Measured, the lean fork cost about 1.8 times the one started as the strand is. Rule: anything that copies a
  conversation is costed against the cache before it is designed.
- **The fork ran in the window's tests from 7a on, against the Claude Code on the PATH**, and nobody saw: every
  `UiTest` that fed a turn's result started one. Its symptom (a file written into a deleted temp folder) was "fixed"
  in 7a by not counting a fork that never started, which treated the one case that showed and left the cause.
  7b found it when `Fork.close` began waiting for its run. Rule: a test JVM runs no background agent it did not ask
  for (the build now sets `-Dmaistro.fork=off`), and a closed owner never writes after it says it is closed (the
  fork's close waits for its run).
- **A test waited for a file to exist instead of for what it was waiting for** (`SnapshotTest`: the message alone is
  worth a save, so the file existed before the reply was in it). It passed on timing until 7b's run. Rule: wait for the
  condition the assertion checks.

### What to keep exactly as it is

- **One fold on both sides.** `SessionFold` is the same code on the host and in every window, so each slice added an
  event and its fold once, and a window that attaches mid-turn is right by construction (the snapshot is the folded
  state, and the events after it follow on).
- **Typed messages over the wire, with ids in a range and a test that walks the registry.** Seven slices added
  commands and events without one mismatch between host and window.
- **The session desk.** One thread, in order, off the command thread, for every change to assets and data, with the
  pending refusals answered on close: nothing waits on a slow disk, and nothing waits forever.
- **Logs, not snapshots, for what grows** (`data.jsonl`, `forks.jsonl`): append-only, a line that does not read is
  skipped, and totals are folded from them on start.
- **Measuring before choosing.** The fork's setup was settled by real runs and their `forks.jsonl`, about $1.10, not by
  argument.
- **The proposal before the build** for anything touching the model's shape, the wire or the threads: each slice's
  shape was agreed before it was written, and none had to be undone.
