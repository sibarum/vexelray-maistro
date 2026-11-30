package dev.vexelray.maistro.windows;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.vexelray.maistro.spi.Tray;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * The real icon, briefly, in this desktop's notification area: its window is found by class and name, as a check
 * finds it, and a posted {@code WM_COMMAND} runs the menu item a click would. It goes again on close.
 */
class WindowsTrayTest {

    private static final Linker LINKER = Linker.nativeLinker();
    private static final SymbolLookup USER32 = SymbolLookup.libraryLookup("user32.dll", Arena.global());
    private static final MethodHandle FIND_WINDOW = LINKER.downcallHandle(USER32.find("FindWindowW").orElseThrow(),
            FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS));
    private static final MethodHandle POST_MESSAGE = LINKER.downcallHandle(USER32.find("PostMessageW").orElseThrow(),
            FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_LONG, JAVA_LONG));

    private static long find(String name) throws Throwable {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment h = (MemorySegment) FIND_WINDOW.invokeExact(
                    a.allocateFrom(WindowsTray.CLASS_NAME, StandardCharsets.UTF_16LE),
                    a.allocateFrom(name, StandardCharsets.UTF_16LE));
            return h.address();
        }
    }

    @Test
    void aPostedCommandRunsItsItemAndClosingTakesTheIconAway() throws Throwable {
        String name = "maistro-tray-test-" + UUID.randomUUID();
        CountDownLatch second = new CountDownLatch(1);
        Tray.Icon icon = new WindowsTray().show(name, null, "Maistro · a test",
                List.of(new Tray.Item("Open", () -> { }), new Tray.Item("Stop", second::countDown)));
        try {
            assertTrue(icon.note().isEmpty() || icon.note().startsWith("the icon's image did not load"),
                    "shown, with Windows' own image since none was given: " + icon.note());
            long hwnd = find(name);
            assertTrue(hwnd != 0, "its window is found by class and name");
            icon.tooltip("Maistro · " + "x".repeat(400));
            int posted = (int) POST_MESSAGE.invokeExact(MemorySegment.ofAddress(hwnd), 0x0111, 2L, 0L);
            assertTrue(posted != 0);
            assertTrue(second.await(5, TimeUnit.SECONDS), "WM_COMMAND 2 ran the second item, as choosing it does");
        } finally {
            icon.close();
        }
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (find(name) != 0 && System.nanoTime() < until) {
            Thread.sleep(10);
        }
        assertEquals(0, find(name), "closed, its window is gone");
    }

    @Test
    void clickingANoticeRunsWhatItWasGiven() throws Throwable {
        String name = "maistro-tray-test-" + UUID.randomUUID();
        CountDownLatch clicked = new CountDownLatch(1);
        Tray.Icon icon = new WindowsTray().show(name, null, "Maistro · a test", List.of(new Tray.Item("Open", () -> { })));
        try {
            // Not icon.notice: that is a real toast on the screen at every build. The click is the same path.
            WindowsTray.whenNoticeClicked(icon, clicked::countDown);
            long hwnd = find(name);
            assertTrue(hwnd != 0);
            int posted = (int) POST_MESSAGE.invokeExact(MemorySegment.ofAddress(hwnd), WindowsTray.CALLBACK, 0L,
                    (long) WindowsTray.NIN_BALLOONUSERCLICK);
            assertTrue(posted != 0);
            assertTrue(clicked.await(5, TimeUnit.SECONDS), "the notice's click ran what it was given");
        } finally {
            icon.close();
        }
    }

    @Test
    void raisingAProcessWithNoWindowRaisesNothing() {
        assertTrue(!new WindowsTray().raise(ProcessHandle.current().pid()), "this test JVM has no window to raise");
        assertTrue(!new WindowsTray().raise(0), "nor has a process that is not one");
    }

    @Test
    void aTooltipIsCutToWhatTheNotificationAreaShows() {
        assertEquals("short", Tray.fit("short"));
        String cut = Tray.fit("y".repeat(300));
        assertEquals(Tray.TIP_MAX, cut.length());
        assertTrue(cut.endsWith("…"));
    }
}
