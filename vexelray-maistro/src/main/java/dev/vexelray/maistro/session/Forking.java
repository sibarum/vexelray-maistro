package dev.vexelray.maistro.session;

/**
 * The fork that keeps the session's data current (docs/sessions.md, <i>The fork that keeps it current</i>), as a
 * window shows it: whether one runs after each turn, whether one is running, how the last one went, and what every one
 * has cost so far.
 *
 * @param state  {@link #IDLE}, {@link #RUNNING}, {@link #DONE}, {@link #FAILED} or {@link #STOPPED}
 * @param detail what the last one came to: how many changes it made, or why it failed; empty while one runs
 * @param runs   how many have finished, this session, failed and stopped ones included
 * @param cost   what they have cost together, in US dollars, as Claude Code reported it
 * @param on     whether one runs after each turn of the main strand: the conversation's switch, saved with it
 * @param behind how many turns of the main strand have ended since one last began: what the lists may not have yet
 */
public record Forking(String state, String detail, int runs, double cost, boolean on, int behind) {

    public static final String IDLE = "idle";
    public static final String RUNNING = "running";
    public static final String DONE = "done";
    public static final String FAILED = "failed";
    /** Ended early, because the switch was turned off while it ran. */
    public static final String STOPPED = "stopped";

    /** None has run, and one will after each turn. */
    public static final Forking NONE = new Forking(IDLE, "", 0, 0, true, 0);

    public Forking {
        state = state == null || state.isEmpty() ? IDLE : state;
        detail = detail == null ? "" : detail;
    }

    /** With nothing behind. */
    public Forking(String state, String detail, int runs, double cost, boolean on) {
        this(state, detail, runs, cost, on, 0);
    }

    /** With the switch on: what a conversation saved before there was a switch reads as. */
    public Forking(String state, String detail, int runs, double cost) {
        this(state, detail, runs, cost, true, 0);
    }

    /** The same, with the switch {@code on}. */
    public Forking switched(boolean on) {
        return new Forking(state, detail, runs, cost, on, behind);
    }

    public boolean running() {
        return state.equals(RUNNING);
    }

    public boolean failed() {
        return state.equals(FAILED);
    }

    public boolean stopped() {
        return state.equals(STOPPED);
    }
}
