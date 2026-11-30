package dev.vexelray.maistro.spi;

import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;

/**
 * An icon in the notification area for a process with no window: a session host's (docs/sessions.md, <i>The
 * icon</i>). One {@code vexelray-maistro-<os>} module provides it through {@link ServiceLoader}, as {@link Detacher} is
 * provided; the host's own code names no OS. Where there is none yet, {@link #show} answers an icon that shows nothing,
 * and says so in its {@link Icon#note}.
 *
 * <p>The framework's tray is for an application with a window, and is created by its first one; a host has none
 * (framework-notes FN-16).
 */
public interface Tray {

    /** The most of a tooltip the notification area shows: 128 UTF-16 units, the last of them its terminator. */
    int TIP_MAX = 127;

    /**
     * A line of the icon's menu.
     *
     * @param label what it says
     * @param run   what choosing it does: run on a thread of its own, so it may block
     */
    record Item(String label, Runnable run) {
    }

    /** An icon shown. */
    interface Icon extends AutoCloseable {

        /** Say {@code text} when the pointer rests on the icon; cut to {@link #TIP_MAX}. Any thread. */
        void tooltip(String text);

        /**
         * Show a notice from the icon, {@code title} over {@code text}, as the operating system shows one (a toast on
         * Windows 10 and later); {@code clicked} runs, on a thread of its own, if the person clicks it. A newer notice
         * replaces one still showing. Any thread.
         */
        void notice(String title, String text, Runnable clicked);

        /** What the caller should know about how it is shown (that it is not, here); empty when nothing. */
        String note();

        /** The icon goes. Any thread; again is nothing. */
        @Override
        void close();
    }

    /**
     * Show an icon: {@code image}, an {@code .ico} file, saying {@code tooltip}, whose menu is {@code menu}, the first
     * item also what double-clicking it does.
     *
     * @param name what names it to the operating system: unique to this process among its icons
     */
    Icon show(String name, Path image, String tooltip, List<Item> menu);

    /**
     * Bring process {@code pid}'s window to the front, restoring it if it is minimized: what an icon's Open in Maistro
     * does once it has asked a running window to show a conversation. The process the person just chose from may take
     * the foreground, and a window cannot raise itself through the framework (framework-notes FN-17). Whether it did;
     * where an OS cannot, nothing, and false.
     */
    default boolean raise(long pid) {
        return false;
    }

    /** {@code text} cut to fit a tooltip: {@link #TIP_MAX} at most, with an ellipsis where it was cut. */
    static String fit(String text) {
        return text.length() <= TIP_MAX ? text : text.substring(0, TIP_MAX - 1) + "…";
    }

    /** The one tray on the class path. */
    static Tray current() {
        List<Tray> found = ServiceLoader.load(Tray.class).stream().map(ServiceLoader.Provider::get).toList();
        if (found.size() != 1) {
            throw new IllegalStateException((found.isEmpty() ? "no" : found.size() + "")
                    + " vexelray-maistro OS modules on the class path; the application's OS-activated profile adds one");
        }
        return found.getFirst();
    }

    /** An icon that shows nothing, where this OS has no tray yet: {@code why} says so. */
    static Icon none(String why) {
        return new Icon() {
            @Override
            public void tooltip(String text) {
            }

            @Override
            public void notice(String title, String text, Runnable clicked) {
            }

            @Override
            public String note() {
                return why;
            }

            @Override
            public void close() {
            }
        };
    }
}
