package dev.vexelray.maistro.author;

/**
 * Who made something in a session: an asset added, an item or a heading of its data changed. The person at the
 * window, the main agent through its tools, or the fork that keeps the data current after each turn
 * (docs/sessions.md, <i>The fork that keeps it current</i>). Said on the wire and on disk by {@link #label}.
 */
public enum Author {
    PERSON("you", "person"),
    AGENT("the agent", "agent"),
    FORK("the fork", "fork");

    private final String says;
    private final String label;

    Author(String says, String label) {
        this.says = says;
        this.label = label;
    }

    /** As the agent is told it. */
    public String says() {
        return says;
    }

    /** Its name on the wire and on disk. */
    public String label() {
        return label;
    }

    /** Who {@code label} names; the person for one this build does not know. */
    public static Author named(String label) {
        for (Author a : values()) {
            if (a.label.equals(label)) {
                return a;
            }
        }
        return PERSON;
    }
}
