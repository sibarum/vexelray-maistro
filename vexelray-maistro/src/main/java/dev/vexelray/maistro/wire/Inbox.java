package dev.vexelray.maistro.wire;

import sibarum.intrabuf.Compat;
import sibarum.intrabuf.annotation.Field;
import sibarum.intrabuf.annotation.IntrabufMessage;

/**
 * What a session host asks a running window (docs/sessions.md, slice 4a), over the window's inbox: a socket each
 * window listens on, found by its discovery file ({@code HostDiscovery.WINDOW}). Kept apart from {@link Down} and
 * {@link Up}, which are a host's and its clients', so neither registry grows by the other's types.
 *
 * <p>Ids are fixed, in 2200 to 2299; a record grows only by a field added at its end.
 */
public final class Inbox {

    private Inbox() {
    }

    /** Show conversation {@code conversation}: its host's icon's Open in Maistro was chosen. Answered by {@link Showing}. */
    @IntrabufMessage(name = "maistro.Show", id = 2200, compat = Compat.BACKWARD)
    public record Show(@Field(nonNull = true) String conversation) {
    }

    /** The window took the {@link Show}, and is opening the conversation. */
    @IntrabufMessage(name = "maistro.Showing", id = 2201, compat = Compat.BACKWARD)
    public record Showing(boolean ok) {
    }
}
