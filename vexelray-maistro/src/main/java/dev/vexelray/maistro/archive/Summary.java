package dev.vexelray.maistro.archive;

import dev.vexelray.maistro.chat.Turn;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.Locale;

/**
 * One saved conversation as a list shows it: enough to pick it, and nothing that needs the whole file.
 *
 * @param messages how many times the human spoke
 * @param running  whether its session host is running now, as its folder's lock says (docs/sessions.md, slice 3b)
 */
public record Summary(String id, String title, long saved, int messages, boolean running) {

    /** A conversation as saved, saying nothing of a host. */
    public Summary(String id, String title, long saved, int messages) {
        this(id, title, saved, messages, false);
    }

    /** As a list orders them: the running ones first, then newest first. */
    public static final Comparator<Summary> LISTED =
            Comparator.comparing((Summary s) -> !s.running()).thenComparing(Comparator.comparingLong(Summary::saved)
                    .reversed()).thenComparing(Summary::id);

    /** Newest first: the order a list of conversations is shown in. */
    public static final Comparator<Summary> NEWEST_FIRST =
            Comparator.comparingLong(Summary::saved).reversed().thenComparing(Summary::id);

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT);

    public Summary {
        title = title == null ? "" : title;
    }

    public static Summary of(Conversation c) {
        int messages = 0;
        for (Turn t : c.transcript().turns()) {
            if (t.who() == Turn.Who.HUMAN) {
                messages++;
            }
        }
        return new Summary(c.id(), c.title(), c.saved(), messages);
    }

    /** The same conversation, with its host running or not. */
    public Summary running(boolean value) {
        return new Summary(id, title, saved, messages, value);
    }

    /** The title, or a stand-in for a conversation that never got one. */
    public String shownTitle() {
        return title.isBlank() ? "(untitled)" : title;
    }

    /** {@code running · 2026-10-18 14:20 · 3 messages}, in {@code zone}; {@code paused · } when no host runs it. */
    public String detail(ZoneId zone) {
        return (running ? "running · " : "paused · ") + WHEN.withZone(zone).format(Instant.ofEpochMilli(saved))
                + " · " + messages
                + (messages == 1 ? " message" : " messages");
    }
}
