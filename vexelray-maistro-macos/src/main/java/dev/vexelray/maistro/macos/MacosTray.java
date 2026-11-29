package dev.vexelray.maistro.macos;

import dev.vexelray.maistro.spi.Tray;

import java.nio.file.Path;
import java.util.List;

/**
 * {@link Tray} where there is none yet: no icon, and the note says so. A session host still runs, and is stopped from
 * the window (Ctrl+Shift+Q). An icon here (a StatusNotifierItem over D-Bus on Linux, an NSStatusItem on macOS) is
 * docs/TODO.md's.
 */
public final class MacosTray implements Tray {

    @Override
    public Icon show(String name, Path image, String tooltip, List<Item> menu) {
        return Tray.none("no notification-area icon on this OS yet; stop the session host from the window");
    }
}
