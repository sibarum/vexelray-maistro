package dev.vexelray.maistro.session;

import dev.vexelray.maistro.archive.Conversation;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Which conversation this is: Maistro's own id for it (which names its file), what it is called, and when it
 * started. The title is empty until the human first speaks.
 */
public record Meta(String id, String title, long started) {

    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT).withZone(ZoneOffset.UTC);

    /**
     * A conversation starting at {@code now}: an id that sorts by time and is safe as a file name, with four random
     * hex digits so two started in one second do not collide.
     */
    public static Meta startingAt(long now) {
        String id = STAMP.format(Instant.ofEpochMilli(now)) + "-"
                + String.format(Locale.ROOT, "%04x", ThreadLocalRandom.current().nextInt(0x10000));
        return new Meta(id, "", now);
    }

    /** Called after {@code message}, if it has no title yet. */
    public Meta titled(String message) {
        return title.isEmpty() ? new Meta(id, Conversation.titleFrom(message), started) : this;
    }
}
