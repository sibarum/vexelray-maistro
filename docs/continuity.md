# Continuity: one conversation that never falls off a cliff

Proposed on 2026-11-29; not yet agreed, and nothing of it is built. It sits under [design.md](design.md), beside
[sessions.md](sessions.md), whose session folders hold what it reads, and [orchestration.md](orchestration.md),
whose *Continuity* section it would replace. When this and another document disagree, this one is the proposal
and the other is what was agreed.

The aim is that a conversation feels like one continuous session however long it runs. What was said recently is
in the agent's context word for word. What was said earlier is there too, at less and less detail the further back
it goes. And nothing is lost: the agent can read any past turn again, exactly as it was, by asking for it.

## Why

Claude Code compacts a conversation when it fills the context window: everything before the cut becomes one
summary, written once, and what the summary dropped is gone. The losses are the details a summary does not think to
keep and an agent later needs exactly: an error message, a path, a number, the reason a choice was made, what the
person said in their own words. Worse, the agent does not know what it lost, so it does not know to ask.

Graded compression with a verbatim archive turns the cliff into a slope. Recent turns stay exact, older ones get
coarser by steps, and every step points back to the turns it covers, so the agent can always go and read them.

**Is it a good idea?** Yes, on three conditions, each a section below. Compression is by **token budget**, not by
age alone, so a quiet week keeps more detail than a busy hour. Every summary line carries an **anchor** back to its
turns, or the agent cannot find what it no longer knows. And what must stay exact is **pinned** and never
compressed at all. Without those, this is compaction with extra steps. It is also a bet that has to win against
the CLI's own compaction on a measure, not on argument (*How to know it works*), and it is dropped if it does not.

## The shape

```
 the agent's context, rebuilt at each roll                       the session folder, on disk
 ┌──────────────────────────────────────────────┐               ┌──────────────────────────────┐
 │ pinned       session data, memories           │◄── never ─────│ data.jsonl (sessions.md)     │
 │              (never compressed)               │   compressed  │ the memory graph (main's)    │
 ├──────────────────────────────────────────────┤               ├──────────────────────────────┤
 │ tier 3       a paragraph per stretch of work  │◄── built ─────│ summaries.jsonl              │
 │ tier 2       a line per topic                 │   from the    │   each entry anchored to a   │
 │ tier 1       a line per turn                  │   verbatim    │   turn range                 │
 ├──────────────────────────────────────────────┤               ├──────────────────────────────┤
 │ verbatim     the last few turns, exactly      │◄──────────────│ turns.jsonl: every turn,     │
 └──────────────────────────────────────────────┘   maistro-   │   exactly, with its time     │
        ▲                                             history ──►└──────────────────────────────┘
        └──── recalled excerpts, attached before a turn, each with its anchor
```

## The three layers

### Pinned: never compressed

Decisions with their reasons, requirements the person stated, objectives, open questions, and anything the person
marks. For a conversation these are its session data ([sessions.md](sessions.md), *Session data*, with the fork
that keeps them current); for a main, its memory graph ([agent-tools.md](agent-tools.md), *Memory graph*). The rule
that makes the rest safe: **what must stay exact is pinned before any summary is allowed to drop it.** A pinned
item still cites the turn it came from.

### Graded summary: by budget, anchored

The context is rebuilt with a budget for each part, as a share of the window:

| Part | Holds | Budget (a setting; to be measured) |
| --- | --- | --- |
| pinned | session data and the memories in scope | up to 10% |
| tier 3 | a paragraph for each stretch of work: what was done, what came of it | up to 5% |
| tier 2 | a line for each topic | up to 5% |
| tier 1 | a line for each turn | up to 10% |
| verbatim | the newest turns, exactly | up to 15% |

The rest of the window is the room the conversation grows into before the next rebuild.

**Filled from the newest back.** The newest turns go in verbatim until their budget is spent. The turns before them
get a line each until tier 1's is spent, then a line per topic, then a paragraph per stretch. So how far back each
tier reaches follows how much was said, not the clock.

**Every line carries an anchor**: the turn range it covers, when that was, and the identifiers it touched (files,
tests, commits, conversation and node ids):

```
[t412–t460 · 2026-11-29 14:05–15:10 · host/HostProcess.java, SessionProcessTest]
  Found a host ignoring Stop when it arrived before its icon was up; the stop action is now set before the host
  publishes where it listens. Tests 30 s → 1 s.
```

An anchor is what turns forgetting into a lookup: the agent sees that something happened there, and what to ask
`maistro-history` for to read it.

**Built from the verbatim, never from another summary.** A tier-2 line is written from the turns it covers, not
from their tier-1 lines; a summary of a summary drifts, and its errors compound. Each entry is keyed by its turn
range and kept in `summaries.jsonl`, so a rebuild writes only the ranges that are new, and an entry is rewritten
only when the turns under it changed (a branch merged into them, say).

**Written by a fork**, as the session data is ([sessions.md](sessions.md), *The fork that keeps it current*): a
throwaway `claude -p` over the turns to summarize, with no tools but the one that writes summary entries. It costs
the main strand nothing.

### The verbatim archive: `maistro-history`

Every turn, exactly, with its time, in the session folder's `turns.jsonl`: an append-only line per turn (its id,
strand, who, time, text, tool calls and their results), written by the host's `Keeper` as each turn ends. The
archive is a file, not a database server: a time range is a scan of a file that is already in time order. An index
beside it comes when a measurement shows the scan is too slow, not before.

The agent reads it through a toolset of its own, `maistro-history`, every tool read-only:

| Tool | Answers |
| --- | --- |
| `read` | turns by id or range (`t412–t460`), exactly |
| `between` | the turns between two times, for "what did we do yesterday afternoon" |
| `grep` | the turns whose text matches a pattern, for an exact string the agent half-remembers |
| `search` | the turns nearest a question, by meaning: the learned retrieval of [design.md](design.md), once it exists |
| `around` | the turns either side of one, for its context |

By default a tool reads this conversation's folder. With `scope: "all"` it reads every session folder the person
has, so one conversation can recall another; each result names its conversation, so a recall is never mistaken
for something said here.

## Rolling the session

The Claude Code CLI owns its context: Maistro cannot rewrite a running session's history in place. So Maistro does
not try. Past a threshold (from the input tokens the CLI reports with each turn's result; when, is *When to roll*
below), the host **rolls** the strand:

1. It lets the turn in progress end, and waits for the summaries the fork has been writing.
2. It builds the new context: the pinned layer, the tiers, the verbatim tail, and a line saying what this is
   ("this conversation continues; earlier turns are summarized above, with anchors; read any of them with
   `maistro-history`").
3. It ends the CLI process and starts a new Claude Code session with that as its opening, and the strand's session
   id becomes the new one. The old id is kept in the archive, so every session the conversation ran in can be traced.
4. The transcript shows a chip: `rolled · t1–t460 summarized`, so it is never invisible (design.md, principle 9).

Resume then resumes the newest session id, as it does today. The CLI's own compaction should not run as well; how
to keep it from running is an open question.

**The prompt cache.** A roll rewrites the start of the context, so the cache is lost once per roll. That is why a
roll is a large step at a threshold, never a little at every turn. Between rolls the context only grows at its end,
and the cache holds.

## When to roll: while nobody is waiting

A roll costs a pause: the summaries to finish, a process to end and another to start, and a first turn that reads
the whole new context. Taken in the middle of a conversation, the person waits for it. Taken while they are away, or
busy elsewhere, nobody does. So the host rolls early when the moment is good, and only rolls at a bad moment when it
must.

**Two thresholds.**

| Threshold | Default (a setting) | What happens |
| --- | --- | --- |
| soft | 40% of the window | the host rolls at the next good moment, and starts preparing now |
| hard | 60% of the window | the host rolls at the next turn boundary, good moment or not |

Below the soft threshold nothing happens; a roll then would throw away detail the window still has room for.

**Prepare early, switch late.** The slow part of a roll is the fork writing the summaries, and it touches nothing the
person sees, so it starts as soon as the soft threshold is passed, in the background, whatever the person is doing.
What waits for a good moment is only the switch: ending the CLI process and starting the new session, which is fast
once the summaries are written. A roll at a good moment is then a few seconds nobody is there to notice.

**A good moment** needs the strand at rest, and the person not attending to this conversation.

- **At rest**: no turn running, no ask waiting for an answer, no message held, and nothing typed in this
  conversation's composer and not yet sent.
- **Not attending**, any one of:
  - **Away**: the machine has had no input, from any device, for 5 minutes. Not the mouse alone: a person reading
    or typing elsewhere is not away.
  - **On another conversation**: no window shows this one, either because none is attached or because the windows
    attached show other conversations, for 2 minutes.
  - **In another program**: the windows showing this conversation have not been the active window for 2 minutes,
    while the machine is in use.
- **Not just after a reply**: at least a minute since the last turn ended, since the person may still be reading
  it, and since a reply that just ended is the likeliest moment for a next question.

**Never**: mid-turn, with an ask waiting, with a draft in the composer, within seconds of a window attaching, or
while a Resume is starting the strand. Those are the hard threshold's to wait out too: it rolls at the next turn
boundary that is not one of them.

**Why away is nearly free.** The prompt cache lives for minutes. A person who comes back after longer than that pays
a full read of the context on their next turn whether or not a roll happened. So a roll taken while they were away
costs no more cache than not rolling, and their next turn reads the new, smaller context instead of the old one.

**Where the signals come from.**

- The strand's state, the asks and the held messages are the host's own.
- **What each window shows** is told to the host by the window, as a new message on the session wire,
  `Down.Attention`: whether this conversation is on screen, whether the window is the active one (tactroller
  reports a window's focus, `FocusChanged`), whether the composer has a draft, and when this window last had input.
  It is sent when one of those changes, at most once a second.
- **Whether the machine is in use** is asked of the operating system: how long since the last input from any device,
  through an OS-module SPI as `Detacher` and `Tray` are (`GetLastInputInfo` on Windows; the screensaver service's
  idle time over D-Bus, or `ext-idle-notify` on Wayland, on Linux; `CGEventSourceSecondsSinceLastEventType` on
  macOS). Only the length of the idle time is read, never what was typed or which program is in front. The stack
  has no such call; when it is written, it gets a framework-notes entry, since every application that wants to
  do work while its person is away needs it, and tactroller, which owns input, is its natural home.

**Visible.** A roll taken early says so: `rolled while you were away · t1–t460 summarized`, or `· while you were in
another conversation`. Each roll logs which signals made the moment good. A setting turns early rolls off, leaving
only the hard threshold.

## Recalling without being asked

Agents use recall tools less than they should. So before each message goes to the agent, the host searches the
archive with it (`grep` on its identifiers, and `search` once that exists), and attaches the best few excerpts, at
most three and a small budget, each with its anchor and marked as recalled rather than said. The context stream's
vector-index section shows what was recalled and why. This is the auto-fetch of [design.md](design.md), *Learning
from use*, pointed at the conversation's own past.

## What could go wrong, and what stops it

| Risk | What stops it |
| --- | --- |
| The agent does not know what it forgot | every summary line is anchored; recall runs unasked |
| Summaries drift as they are re-summarized | each tier is written from the verbatim, never from a summary |
| A detail that mattered is summarized away | it is pinned first; the verbatim is always there to read |
| Age is not relevance: a month-old decision matters more than an hour-old aside | the pinned layer, and search by meaning, both ignore age |
| Cost: forks, and the cache lost at each roll | rolls are rare and large; summaries are cached by range and written once; a roll while the person is away costs no extra cache |
| A roll pauses the person mid-conversation | summaries are prepared early; the switch waits for a moment nobody is waiting, until the hard threshold |
| The archive holds everything said, secrets included | it is what `conversation.json` holds already; its keeping is sessions.md's open question on retention |

## How to know it works

A benchmark, run before any of this is on by default: a scripted conversation, long enough to roll several times,
that plants exact details early (an error code, a path, a person's stated requirement, a decision and its reason)
and asks for them much later, with and without being prompted to look. It is run three ways: with the CLI's own
compaction, with this, and with no compaction where it still fits. The measures are how many details come back
exactly, what the run cost, and how many turns the agent took to answer, and, with early rolls on, how long the
person waited on rolls they were there for. This is shipped only if it is clearly better on the first without being
much worse on the others.

## What it changes in the other documents

- **orchestration.md**, *Continuity*: main stops relying on the CLI's compaction; it rolls, as here, with the
  memory graph as its pinned layer.
- **sessions.md**: each session folder gains `turns.jsonl` and `summaries.jsonl`, and the host gains the roll.
- **The code**: a turn gains its time, set by the host on the event that makes it, so the host and every window fold
  the same time; today a `Turn` has none.

## Slices, in order

After the sessions milestone, whose session data and fork it builds on, and after the memory graph, which is
main's pinned layer.

1. **The archive.** A turn's time on the wire; `turns.jsonl` written by the host; `maistro-history` with `read`,
   `between`, `grep` and `around`, for this conversation and for all.
2. **Summaries.** The tiers, anchored, written by the fork from the verbatim and cached by range; shown in the
   context pane, so a person can see what the agent will see.
3. **Rolling.** The hard threshold, the rebuilt context, the new session, the chip, and Resume of the newest session.
4. **Good moments.** The soft threshold and preparing early; `Down.Attention` from each window; the machine's idle
   time, on Windows first; the early roll and its chip.
5. **Recall unasked.** The search before each message, its budget, and its section in the context stream.
6. **The benchmark**, and the decision whether this is on by default.
7. **Search by meaning**, once learned retrieval exists (design.md, milestone 7).

## Open questions

- **The budgets and the thresholds**: the tables' numbers are starting points; the benchmark sets them.
- **The good moment's timings** (5 minutes away, 2 minutes elsewhere, a minute after a reply): starting points,
  set by how often an early roll is taken and how often a person comes back to find one still running.
- **The machine's idle time on Linux**: Wayland gives an application idle notifications only through
  `ext-idle-notify`, which not every compositor offers; without it, only Maistro's own signals are left.
- **Keeping the CLI's own compaction from running** during a rolled conversation: answered for one process,
  `DISABLE_AUTO_COMPACT=1` in its environment (`-Dmaistro.compact=off`, sessions.md *Compaction*), which leaves
  `/compact`; what is left is when the roll turns it off and on.
- **A topic, for tier 2**: cut by the map's nodes (a topic is the node a stretch of turns grew), by time gaps, or by
  the fork's judgement.
- **Scope of recall across conversations**: every conversation the person has, or only those of one main or one
  project, once orchestration gives conversations owners.
- **What a branch contributes**: whether a branch's turns are summarized into its parent's tiers once it merges,
  or stay in the branch's own archive and are reached through the merge note.
