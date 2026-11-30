package dev.vexelray.maistro.assets;

/**
 * One thing a session works on (docs/sessions.md, <i>Assets</i>): a folder, a file or a web address, with a note
 * saying what it is for and who added it. A folder does real work, since it is where the agent may change things;
 * the rest are pointers the agent reads with its tools.
 *
 * @param kind    what it is
 * @param address where it is: a folder's or file's real path, as the host found it on disk, or the URL as given.
 *                What names it in the list: two entries never share one
 * @param note    what it is for, in a line; empty for none
 * @param by      who added it
 * @param added   when, epoch milliseconds
 */
public record Asset(Kind kind, String address, String note, By by, long added) {

    /** The longest note kept; a longer one is cut there. */
    public static final int NOTE_MAX = 200;

    public Asset {
        if (kind == null || address == null || address.isBlank()) {
            throw new IllegalArgumentException("an asset needs a kind and an address");
        }
        note = note(note);
        by = by == null ? By.PERSON : by;
    }

    /** {@code text} as a note: one line, trimmed, at most {@link #NOTE_MAX} characters. */
    public static String note(String text) {
        if (text == null) {
            return "";
        }
        String one = text.replaceAll("\\s*[\\r\\n]+\\s*", " ").strip();
        return one.length() > NOTE_MAX ? one.substring(0, NOTE_MAX) : one;
    }

    public Asset withNote(String value) {
        return new Asset(kind, address, value, by, added);
    }

    /** How the agent is told of it, in a line: {@code folder C:\work\lib: the shared library (added by you)}. */
    public String line() {
        return kind.label() + " " + address + (note.isEmpty() ? "" : ": " + note) + " (added by " + by.says() + ")";
    }

    /** What an asset is, and what it does for the agent. */
    public enum Kind {
        FOLDER("folder", true),
        /** A folder holding a git repository: a folder in every way, said as what it is. */
        REPOSITORY("repository", true),
        FILE("file", false),
        URL("url", false);

        private final String label;
        private final boolean folder;

        Kind(String label, boolean folder) {
            this.label = label;
            this.folder = folder;
        }

        /** Its name in a list, on the wire and on disk. */
        public String label() {
            return label;
        }

        /**
         * Whether it is a folder: given to each strand's Claude Code as {@code --add-dir}, and one of the folders the
         * agent may change things in.
         */
        public boolean isFolder() {
            return folder;
        }

        /** The kind called {@code label}; {@link #FILE} for one this build does not know, so it is still listed. */
        public static Kind named(String label) {
            for (Kind k : values()) {
                if (k.label.equals(label)) {
                    return k;
                }
            }
            return FILE;
        }
    }

    /** Who added an asset. */
    public enum By {
        PERSON("you", "person"),
        AGENT("the agent", "agent");

        private final String says;
        private final String label;

        By(String says, String label) {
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
        public static By named(String label) {
            for (By b : values()) {
                if (b.label.equals(label)) {
                    return b;
                }
            }
            return PERSON;
        }
    }
}
