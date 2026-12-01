package dev.vexelray.maistro.agent;

import sibarum.probe.Log;

import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * When Claude Code compacts a strand's conversation, and what its summary is to keep (docs/sessions.md,
 * <i>Compaction</i>). Claude Code decides how short the summary is; Maistro decides when, and what must survive it.
 *
 * <p>Seen in Claude Code 2.1.330 (real-auto-compact.jsonl): {@code CLAUDE_AUTOCOMPACT_PCT_OVERRIDE} is the share of
 * the window at which it compacts, {@code CLAUDE_CODE_AUTO_COMPACT_WINDOW} the window in tokens that share is of, and
 * {@code DISABLE_AUTO_COMPACT} turns automatic compaction off and leaves {@code /compact}. A section headed
 * {@code ## Compact Instructions} in the system prompt is followed by the summary. An automatic compaction comes at the
 * start of a turn, after the person's message is written and before the reply. A fork ignores the share.
 *
 * @param auto    whether Claude Code compacts by itself; off, only a {@code /compact} does
 * @param percent the share of the window at which it does, 1 to 100; 0 for Claude Code's own
 * @param window  the window in tokens the share is of; 0 for the model's own
 * @param keep    what a summary must keep, as instructions; empty for none
 */
public record Compaction(boolean auto, int percent, long window, String keep) {

    private static final Log LOG = Log.of("vexelray-maistro.agent");

    /** What a summary keeps unless told otherwise: what an agent later needs exactly and cannot know it lost. */
    public static final String KEEP = """
            Keep these exactly as they were, not paraphrased: error messages, file paths, commands, numbers and \
            identifiers the work still depends on; what the person asked for, in their own words; each decision \
            with its reason; and what was tried and did not work, with why. The session's lists (maistro-session) \
            need no summary: Maistro gives them again after a compaction.""";

    /** Claude Code's own threshold and window, with {@link #KEEP}. */
    public static final Compaction CLAUDE_CODE = new Compaction(true, 0, 0, KEEP);

    public Compaction {
        percent = Math.clamp(percent, 0, 100);
        window = Math.max(0, window);
        keep = keep == null ? "" : keep.strip();
    }

    /**
     * The child's environment for this: a variable to set, or one to remove (a null value), so one inherited from
     * the person's own shell does not undo what was asked. Claude Code's own threshold leaves theirs as it is.
     */
    public Map<String, String> environment() {
        Map<String, String> env = new HashMap<>();
        if (!auto) {
            env.put("DISABLE_AUTO_COMPACT", "1");
            return Collections.unmodifiableMap(env);
        }
        if (percent > 0) {
            env.put("CLAUDE_AUTOCOMPACT_PCT_OVERRIDE", Integer.toString(percent));
            env.put("DISABLE_AUTO_COMPACT", null);
        }
        if (window > 0) {
            env.put("CLAUDE_CODE_AUTO_COMPACT_WINDOW", Long.toString(window));
        }
        return Collections.unmodifiableMap(env);
    }

    /**
     * What the window shows of when it compacts: {@code off}, {@code Claude Code's}, {@code 70%} or
     * {@code 70% of 200,000}.
     */
    public String said() {
        if (!auto) {
            return OFF;
        }
        String at = percent == 0 ? OWN : percent + "%";
        return window == 0 ? at : String.format(Locale.ROOT, "%s of %,d", at, window);
    }

    /**
     * When to compact as a person types it, what a summary keeps as {@code keep}: what {@link #said} shows, the window
     * also as {@code 200k} or {@code 200000}, and {@code default} for Claude Code's own. Empty if it does not read.
     */
    public static Optional<Compaction> fromSaid(String text, String keep) {
        String s = text.strip().toLowerCase(Locale.ROOT).replace('’', '\'');
        long window = 0;
        int of = s.indexOf(" of ");
        if (of >= 0) {
            window = count(s.substring(of + 4).replace(",", ""));
            if (window <= 0) {
                return Optional.empty();
            }
            s = s.substring(0, of).strip();
        }
        if (s.equals(OFF) && window == 0) {
            return Optional.of(new Compaction(false, 0, 0, keep));
        }
        if (s.isEmpty() || s.equals(OWN.toLowerCase(Locale.ROOT)) || s.equals("default")) {
            return Optional.of(new Compaction(true, 0, window, keep));
        }
        if (!s.endsWith("%")) {
            return Optional.empty();
        }
        try {
            int p = Integer.parseInt(s.substring(0, s.length() - 1).strip());
            return p < 1 || p > 100 ? Optional.empty()
                    : Optional.of(new Compaction(true, p, window, keep));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static final String OFF = "off";
    private static final String OWN = "Claude Code's";

    /** The system prompt's section saying what a summary keeps; empty when it keeps nothing in particular. */
    public String prompt() {
        return keep.isEmpty() ? "" : "## Compact Instructions\n" + keep;
    }

    /**
     * The compaction {@code -Dmaistro.compact} ({@code off}, or a share such as {@code 70%}),
     * {@code -Dmaistro.compact.window} (tokens, such as {@code 200000} or {@code 200k}) and
     * {@code -Dmaistro.compact.keep} (the instructions, or {@code none}) say; {@link #CLAUDE_CODE}'s for any not said
     * or not read.
     */
    public static Compaction fromProperties() {
        return parse(System.getProperty("maistro.compact", ""), System.getProperty("maistro.compact.window", ""),
                System.getProperty("maistro.compact.keep", ""));
    }

    /** As {@link #fromProperties}, from the three values as said. */
    public static Compaction parse(String at, String window, String keep) {
        String a = at.strip().toLowerCase(Locale.ROOT);
        boolean auto = !a.equals("off");
        int percent = auto && !a.isEmpty() ? share(a) : 0;
        String k = keep.strip();
        return new Compaction(auto, percent, tokens(window), k.isEmpty() ? KEEP : k.equalsIgnoreCase("none") ? "" : k);
    }

    private static int share(String said) {
        String s = said.endsWith("%") ? said.substring(0, said.length() - 1).strip() : said;
        try {
            int p = Integer.parseInt(s);
            if (p >= 1 && p <= 100) {
                return p;
            }
        } catch (NumberFormatException e) {
            // said below
        }
        LOG.warn("maistro.compact={} is neither off nor a share from 1% to 100%; Claude Code's own threshold is kept",
                said);
        return 0;
    }

    private static long tokens(String said) {
        long n = count(said);
        if (n < 0) {
            LOG.warn("maistro.compact.window={} is not a number of tokens; the model's own window is kept", said);
            return 0;
        }
        return n;
    }

    /** {@code 200000}, {@code 200k} or {@code 1m} tokens; 0 for nothing said, -1 for what does not read. */
    private static long count(String said) {
        String s = said.strip().toLowerCase(Locale.ROOT);
        if (s.isEmpty()) {
            return 0;
        }
        long unit = s.endsWith("k") ? 1_000 : s.endsWith("m") ? 1_000_000 : 1;
        try {
            long n = Long.parseLong(unit == 1 ? s : s.substring(0, s.length() - 1).strip()) * unit;
            return n > 0 ? n : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
