package dev.vexelray.maistro.session;

/**
 * The fork that keeps the session's data current (docs/sessions.md, <i>The fork that keeps it current</i>), as a
 * window shows it: whether one is running, how the last one went, and what every one has cost so far.
 *
 * @param state  {@link #IDLE}, {@link #RUNNING}, {@link #DONE} or {@link #FAILED}
 * @param detail what the last one came to: how many changes it made, or why it failed; empty while one runs
 * @param runs   how many have finished, this session, failed ones included
 * @param cost   what they have cost together, in US dollars, as Claude Code reported it
 */
public record Forking(String state, String detail, int runs, double cost) {

    public static final String IDLE = "idle";
    public static final String RUNNING = "running";
    public static final String DONE = "done";
    public static final String FAILED = "failed";

    /** None has run. */
    public static final Forking NONE = new Forking(IDLE, "", 0, 0);

    public Forking {
        state = state == null || state.isEmpty() ? IDLE : state;
        detail = detail == null ? "" : detail;
    }

    public boolean running() {
        return state.equals(RUNNING);
    }

    public boolean failed() {
        return state.equals(FAILED);
    }
}
