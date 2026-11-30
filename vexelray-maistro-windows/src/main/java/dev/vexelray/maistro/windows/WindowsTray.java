package dev.vexelray.maistro.windows;

import dev.vexelray.maistro.spi.Tray;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_CHAR;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.lang.foreign.ValueLayout.JAVA_SHORT;

/**
 * {@link Tray} on Windows: {@code Shell_NotifyIconW} through the foreign function API, for a process with no window
 * (framework-notes FN-16). Each icon has a thread of its own, a platform thread that creates a hidden window to own
 * the icon and receive its messages, and runs that window's message loop; Windows calls back into Java
 * ({@link #wndProc}) only on that thread. The menu is shown there too ({@code TrackPopupMenu}), and what an item does is
 * run on a thread of its own, so the loop is never held up. Modelled on the framework's {@code Win32Tray}, whose
 * wrappers are not public.
 *
 * <p>The hidden window's class is {@value #CLASS_NAME} and its title the icon's name, so a tool can find it
 * ({@code FindWindowW}) and post it {@code WM_COMMAND} with an item's number (1 for the first), which runs that item as
 * choosing it from the menu does: how a check reaches the menu without a pointer.
 */
public final class WindowsTray implements Tray {

    /** The hidden windows' class. */
    public static final String CLASS_NAME = "MaistroSessionTray";

    private static final int WM_DESTROY = 0x0002;
    private static final int WM_NULL = 0x0000;
    private static final int WM_COMMAND = 0x0111;
    private static final int WM_CONTEXTMENU = 0x007B;
    private static final int WM_LBUTTONDBLCLK = 0x0203;
    private static final int WM_RBUTTONUP = 0x0205;
    private static final int WM_APP = 0x8000;
    /** The icon's messages to its window. */
    static final int CALLBACK = WM_APP + 1;
    /** Posted by {@link Shown#close} from any thread: the window goes, and its loop ends. */
    private static final int CLOSE = WM_APP + 2;

    private static final int WS_POPUP = 0x80000000;
    private static final int NIM_ADD = 0;
    private static final int NIM_MODIFY = 1;
    private static final int NIM_DELETE = 2;
    private static final int NIF_MESSAGE = 0x1;
    private static final int NIF_ICON = 0x2;
    private static final int NIF_TIP = 0x4;
    private static final int NIF_INFO = 0x10;
    private static final int NIIF_INFO = 0x1;
    /** The icon's message when its notice is clicked: {@code WM_USER + 5}. */
    static final int NIN_BALLOONUSERCLICK = 0x0405;
    private static final int IMAGE_ICON = 1;
    private static final int LR_LOADFROMFILE = 0x10;
    private static final int LR_DEFAULTSIZE = 0x40;
    private static final int LR_SHARED = 0x8000;
    private static final int IDI_APPLICATION = 32512;
    private static final int SM_CXSMICON = 49;
    private static final int SM_CYSMICON = 50;
    private static final int MF_STRING = 0;
    private static final int TPM_RIGHTBUTTON = 0x2;
    private static final int TPM_NONOTIFY = 0x80;
    private static final int TPM_RETURNCMD = 0x100;

    /** {@code sizeof(NOTIFYICONDATAW)} on x64, with every field since Vista. */
    private static final int NOTIFYICONDATA_SIZE = 976;
    private static final int NID_HWND = 8;
    private static final int NID_UID = 16;
    private static final int NID_FLAGS = 20;
    private static final int NID_CALLBACK = 24;
    private static final int NID_ICON = 32;
    private static final int NID_TIP = 40;
    private static final int NID_INFO = 304;
    private static final int NID_INFO_TITLE = 820;
    private static final int NID_INFO_FLAGS = 948;
    /** The most of a notice's text and title, their terminators aside: 256 and 64 UTF-16 units. */
    private static final int INFO_MAX = 255;
    private static final int INFO_TITLE_MAX = 63;
    /** {@code sizeof(WNDCLASSEXW)} on x64. */
    private static final int WNDCLASSEX_SIZE = 80;
    /** {@code sizeof(MSG)} on x64. */
    private static final int MSG_SIZE = 48;

    private static final Linker LINKER = Linker.nativeLinker();
    private static final SymbolLookup USER32 = SymbolLookup.libraryLookup("user32.dll", Arena.global());
    private static final SymbolLookup KERNEL32 = SymbolLookup.libraryLookup("kernel32.dll", Arena.global());
    private static final SymbolLookup SHELL32 = SymbolLookup.libraryLookup("shell32.dll", Arena.global());

    private static final MethodHandle GET_MODULE_HANDLE = fn(KERNEL32, "GetModuleHandleW",
            FunctionDescriptor.of(ADDRESS, ADDRESS));
    private static final MethodHandle REGISTER_CLASS = fn(USER32, "RegisterClassExW",
            FunctionDescriptor.of(JAVA_SHORT, ADDRESS));
    private static final MethodHandle CREATE_WINDOW = fn(USER32, "CreateWindowExW",
            FunctionDescriptor.of(ADDRESS, JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT,
                    ADDRESS, ADDRESS, ADDRESS, ADDRESS));
    private static final MethodHandle DEF_WINDOW_PROC = fn(USER32, "DefWindowProcW",
            FunctionDescriptor.of(JAVA_LONG, ADDRESS, JAVA_INT, JAVA_LONG, JAVA_LONG));
    private static final MethodHandle GET_MESSAGE = fn(USER32, "GetMessageW",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT));
    private static final MethodHandle TRANSLATE_MESSAGE = fn(USER32, "TranslateMessage",
            FunctionDescriptor.of(JAVA_INT, ADDRESS));
    private static final MethodHandle DISPATCH_MESSAGE = fn(USER32, "DispatchMessageW",
            FunctionDescriptor.of(JAVA_LONG, ADDRESS));
    private static final MethodHandle POST_MESSAGE = fn(USER32, "PostMessageW",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_LONG, JAVA_LONG));
    private static final MethodHandle DESTROY_WINDOW = fn(USER32, "DestroyWindow", FunctionDescriptor.of(JAVA_INT, ADDRESS));
    private static final MethodHandle POST_QUIT = fn(USER32, "PostQuitMessage", FunctionDescriptor.ofVoid(JAVA_INT));
    private static final MethodHandle CREATE_POPUP_MENU = fn(USER32, "CreatePopupMenu", FunctionDescriptor.of(ADDRESS));
    private static final MethodHandle APPEND_MENU = fn(USER32, "AppendMenuW",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_LONG, ADDRESS));
    private static final MethodHandle TRACK_POPUP_MENU = fn(USER32, "TrackPopupMenu",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS, ADDRESS));
    private static final MethodHandle DESTROY_MENU = fn(USER32, "DestroyMenu", FunctionDescriptor.of(JAVA_INT, ADDRESS));
    private static final MethodHandle SET_FOREGROUND = fn(USER32, "SetForegroundWindow",
            FunctionDescriptor.of(JAVA_INT, ADDRESS));
    private static final MethodHandle GET_CURSOR_POS = fn(USER32, "GetCursorPos", FunctionDescriptor.of(JAVA_INT, ADDRESS));
    private static final MethodHandle LOAD_IMAGE = fn(USER32, "LoadImageW",
            FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT));
    private static final MethodHandle DESTROY_ICON = fn(USER32, "DestroyIcon", FunctionDescriptor.of(JAVA_INT, ADDRESS));
    private static final MethodHandle REGISTER_MESSAGE = fn(USER32, "RegisterWindowMessageW",
            FunctionDescriptor.of(JAVA_INT, ADDRESS));
    private static final MethodHandle GET_SYSTEM_METRICS = fn(USER32, "GetSystemMetrics",
            FunctionDescriptor.of(JAVA_INT, JAVA_INT));
    private static final MethodHandle NOTIFY_ICON = fn(SHELL32, "Shell_NotifyIconW",
            FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS));

    /** The icon each hidden window owns, by the window's address: how {@link #wndProc} finds its icon. */
    private static final Map<Long, Shown> SHOWN = new ConcurrentHashMap<>();
    private static final AtomicBoolean REGISTERED = new AtomicBoolean();
    /** Explorer's broadcast when it starts again: every icon must be added again. */
    private static volatile int taskbarCreated;

    @Override
    public Icon show(String name, Path image, String tooltip, List<Item> menu) {
        Shown s = new Shown(name, image, Tray.fit(tooltip), List.copyOf(menu));
        Thread.ofPlatform().daemon().name("maistro-tray").start(s::loop);
        try {
            if (!s.ready.await(5, TimeUnit.SECONDS)) {
                return Tray.none("the notification-area icon did not come up within 5s");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Tray.none("interrupted showing the notification-area icon");
        }
        return s.failure.isEmpty() ? s : Tray.none(s.failure);
    }

    private static final MethodHandle FIND_WINDOW_EX = fn(USER32, "FindWindowExW",
            FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS));
    private static final MethodHandle GET_WINDOW_PID = fn(USER32, "GetWindowThreadProcessId",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
    private static final MethodHandle IS_VISIBLE = fn(USER32, "IsWindowVisible", FunctionDescriptor.of(JAVA_INT, ADDRESS));
    private static final MethodHandle IS_ICONIC = fn(USER32, "IsIconic", FunctionDescriptor.of(JAVA_INT, ADDRESS));
    private static final MethodHandle GET_WINDOW = fn(USER32, "GetWindow",
            FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_INT));
    private static final MethodHandle SHOW_WINDOW = fn(USER32, "ShowWindow",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT));
    private static final int GW_OWNER = 4;
    private static final int SW_RESTORE = 9;

    /**
     * Process {@code pid}'s visible, unowned top-level window, to the front: walked with {@code FindWindowExW}, which
     * needs no callback, unlike {@code EnumWindows}. Restored first if minimized. Windows gives the foreground only to
     * the process the person last worked in, or one it lets: this host, just after its icon's menu was used.
     */
    @Override
    public boolean raise(long pid) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment owner = a.allocate(JAVA_INT);
            MemorySegment w = MemorySegment.NULL;
            while (true) {
                w = (MemorySegment) FIND_WINDOW_EX.invokeExact(MemorySegment.NULL, w, MemorySegment.NULL,
                        MemorySegment.NULL);
                if (w.address() == 0) {
                    return false;
                }
                int ignored = (int) GET_WINDOW_PID.invokeExact(w, owner);
                if (Integer.toUnsignedLong(owner.get(JAVA_INT, 0)) != pid
                        || (int) IS_VISIBLE.invokeExact(w) == 0
                        || ((MemorySegment) GET_WINDOW.invokeExact(w, GW_OWNER)).address() != 0) {
                    continue;
                }
                if ((int) IS_ICONIC.invokeExact(w) != 0) {
                    int ignoredToo = (int) SHOW_WINDOW.invokeExact(w, SW_RESTORE);
                }
                return call(SET_FOREGROUND, w) != 0;
            }
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Give {@code icon} what clicking its notice does, without showing a notice: a test checks the click's path with
     * this, since a real notice is a toast on the person's screen at every build.
     */
    static void whenNoticeClicked(Icon icon, Runnable clicked) {
        if (icon instanceof Shown s) {
            s.whenNoticeClicked(clicked);
        }
    }

    /** One icon, and the thread that runs its window. */
    private static final class Shown implements Icon {

        private final String name;
        private final Path image;
        private final List<Item> menu;
        final CountDownLatch ready = new CountDownLatch(1);
        /** Why it could not be shown; empty when it was. Written before {@link #ready}. */
        volatile String failure = "";
        private volatile String tip;
        private volatile MemorySegment hwnd = MemorySegment.NULL;
        private volatile MemorySegment hicon = MemorySegment.NULL;
        private volatile boolean ownsIcon;
        private volatile String note = "";
        /** What clicking the newest notice does; null before the first. */
        private volatile Runnable noticeClicked;
        private final AtomicBoolean closed = new AtomicBoolean();

        Shown(String name, Path image, String tip, List<Item> menu) {
            this.name = name;
            this.image = image;
            this.tip = tip;
            this.menu = menu;
        }

        /** The icon's thread: its window, its icon, then its message loop until {@link #close}. */
        void loop() {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment instance = (MemorySegment) GET_MODULE_HANDLE.invokeExact(MemorySegment.NULL);
                registerClass(instance);
                hwnd = (MemorySegment) CREATE_WINDOW.invokeExact(0, a.allocateFrom(CLASS_NAME, StandardCharsets.UTF_16LE),
                        a.allocateFrom(name, StandardCharsets.UTF_16LE), WS_POPUP, 0, 0, 0, 0, MemorySegment.NULL,
                        MemorySegment.NULL, instance, MemorySegment.NULL);
                if (hwnd.address() == 0) {
                    failure = "could not create the notification-area icon's window";
                    ready.countDown();
                    return;
                }
                SHOWN.put(hwnd.address(), this);
                loadIcon(a);
                if (!notifyIcon(NIM_ADD, NIF_MESSAGE | NIF_ICON | NIF_TIP)) {
                    note = "the notification area refused the icon (is Explorer running?); it is added when it starts";
                }
                ready.countDown();
                MemorySegment msg = a.allocate(MSG_SIZE);
                while ((int) GET_MESSAGE.invokeExact(msg, MemorySegment.NULL, 0, 0) > 0) {
                    int ignored = (int) TRANSLATE_MESSAGE.invokeExact(msg);
                    long ignoredToo = (long) DISPATCH_MESSAGE.invokeExact(msg);
                }
            } catch (Throwable t) {
                failure = "the notification-area icon failed: " + t;
                ready.countDown();
            } finally {
                notifyIcon(NIM_DELETE, 0);
                SHOWN.remove(hwnd.address());
                if (ownsIcon && hicon.address() != 0) {
                    call(DESTROY_ICON, hicon);
                }
            }
        }

        private void loadIcon(Arena a) throws Throwable {
            int cx = (int) GET_SYSTEM_METRICS.invokeExact(SM_CXSMICON);
            int cy = (int) GET_SYSTEM_METRICS.invokeExact(SM_CYSMICON);
            if (image != null) {
                hicon = (MemorySegment) LOAD_IMAGE.invokeExact(MemorySegment.NULL,
                        a.allocateFrom(image.toAbsolutePath().toString(), StandardCharsets.UTF_16LE), IMAGE_ICON, cx,
                        cy, LR_LOADFROMFILE);
                ownsIcon = hicon.address() != 0;
            }
            if (hicon.address() == 0) {
                // Windows' own application icon, shared: never destroyed.
                hicon = (MemorySegment) LOAD_IMAGE.invokeExact(MemorySegment.NULL,
                        MemorySegment.ofAddress(IDI_APPLICATION), IMAGE_ICON, 0, 0, LR_SHARED | LR_DEFAULTSIZE);
                note = "the icon's image did not load from " + image + "; it shows Windows' own";
            }
        }

        /** {@code Shell_NotifyIconW(op)} for this icon, with {@code flags} saying which fields count. */
        boolean notifyIcon(int op, int flags) {
            return notifyIcon(op, flags, "", "");
        }

        /** As {@link #notifyIcon(int, int)}, with a notice's {@code infoTitle} and {@code info} under NIF_INFO. */
        boolean notifyIcon(int op, int flags, String infoTitle, String info) {
            if (hwnd.address() == 0) {
                return false;
            }
            try (Arena a = Arena.ofConfined()) {
                MemorySegment nid = a.allocate(NOTIFYICONDATA_SIZE);
                nid.set(JAVA_INT, 0, NOTIFYICONDATA_SIZE);
                nid.set(ADDRESS, NID_HWND, hwnd);
                nid.set(JAVA_INT, NID_UID, 1);
                nid.set(JAVA_INT, NID_FLAGS, flags);
                nid.set(JAVA_INT, NID_CALLBACK, CALLBACK);
                nid.set(ADDRESS, NID_ICON, hicon);
                String t = tip;
                for (int i = 0; i < t.length() && i < Tray.TIP_MAX; i++) {
                    nid.set(JAVA_CHAR, NID_TIP + 2L * i, t.charAt(i));
                }
                if ((flags & NIF_INFO) != 0) {
                    for (int i = 0; i < info.length() && i < INFO_MAX; i++) {
                        nid.set(JAVA_CHAR, NID_INFO + 2L * i, info.charAt(i));
                    }
                    for (int i = 0; i < infoTitle.length() && i < INFO_TITLE_MAX; i++) {
                        nid.set(JAVA_CHAR, NID_INFO_TITLE + 2L * i, infoTitle.charAt(i));
                    }
                    nid.set(JAVA_INT, NID_INFO_FLAGS, NIIF_INFO);
                }
                return call(NOTIFY_ICON, op, nid) != 0;
            }
        }

        /** What a message to this icon's window does; null for Windows' default. On the icon's thread. */
        Long handle(int msg, long wParam, long lParam) {
            if (msg == CALLBACK) {
                int mouse = (int) (lParam & 0xFFFF);
                if (mouse == NIN_BALLOONUSERCLICK) {
                    Runnable clicked = noticeClicked;
                    if (clicked != null) {
                        Thread.ofVirtual().name("maistro-tray-notice").start(clicked);
                    }
                } else if (mouse == WM_LBUTTONDBLCLK && !menu.isEmpty()) {
                    run(0);
                } else if (mouse == WM_RBUTTONUP || mouse == WM_CONTEXTMENU) {
                    showMenu();
                }
                return 0L;
            }
            if (msg == WM_COMMAND) {
                int item = (int) (wParam & 0xFFFF) - 1;
                if (item >= 0 && item < menu.size()) {
                    run(item);
                }
                return 0L;
            }
            if (msg == CLOSE) {
                call(DESTROY_WINDOW, hwnd);
                return 0L;
            }
            if (msg == WM_DESTROY) {
                try {
                    POST_QUIT.invokeExact(0);
                } catch (Throwable ignored) {
                    // The loop then ends on the window's going instead.
                }
                return 0L;
            }
            if (msg != 0 && msg == taskbarCreated) {
                notifyIcon(NIM_ADD, NIF_MESSAGE | NIF_ICON | NIF_TIP);
                return 0L;
            }
            return null;
        }

        private void showMenu() {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment m = (MemorySegment) CREATE_POPUP_MENU.invokeExact();
                for (int i = 0; i < menu.size(); i++) {
                    call(APPEND_MENU, m, MF_STRING, (long) (i + 1),
                            a.allocateFrom(menu.get(i).label(), StandardCharsets.UTF_16LE));
                }
                MemorySegment pt = a.allocate(8);
                call(GET_CURSOR_POS, pt);
                // Without this, the menu does not close when the pointer clicks elsewhere (KB135788).
                call(SET_FOREGROUND, hwnd);
                int chosen = call(TRACK_POPUP_MENU, m, TPM_RETURNCMD | TPM_NONOTIFY | TPM_RIGHTBUTTON,
                        pt.get(JAVA_INT, 0), pt.get(JAVA_INT, 4), 0, hwnd, MemorySegment.NULL);
                call(POST_MESSAGE, hwnd, WM_NULL, 0L, 0L);
                call(DESTROY_MENU, m);
                if (chosen > 0 && chosen <= menu.size()) {
                    run(chosen - 1);
                }
            } catch (Throwable ignored) {
                // A menu that could not be shown chooses nothing.
            }
        }

        /** Item {@code i}'s work, on a thread of its own, so the loop goes on. */
        private void run(int i) {
            Item item = menu.get(i);
            Thread.ofVirtual().name("maistro-tray-" + (i + 1)).start(item.run());
        }

        @Override
        public void tooltip(String text) {
            tip = Tray.fit(text);
            if (!closed.get()) {
                notifyIcon(NIM_MODIFY, NIF_TIP);
            }
        }

        @Override
        public void notice(String title, String text, Runnable clicked) {
            noticeClicked = clicked;
            if (!closed.get()) {
                notifyIcon(NIM_MODIFY, NIF_INFO, title, text);
            }
        }

        /** What clicking a notice does, given without showing one: for a test, which must not toast the desk. */
        void whenNoticeClicked(Runnable clicked) {
            noticeClicked = clicked;
        }

        @Override
        public String note() {
            return note;
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                notifyIcon(NIM_DELETE, 0);
                if (hwnd.address() != 0) {
                    call(POST_MESSAGE, hwnd, CLOSE, 0L, 0L);
                }
            }
        }
    }

    /** Every icon's window's procedure: its icon's {@link Shown#handle}, else Windows' default. Never throws. */
    static long wndProc(MemorySegment hwnd, int msg, long wParam, long lParam) {
        try {
            Shown s = SHOWN.get(hwnd.address());
            if (s != null) {
                Long done = s.handle(msg, wParam, lParam);
                if (done != null) {
                    return done;
                }
            }
            return (long) DEF_WINDOW_PROC.invokeExact(hwnd, msg, wParam, lParam);
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static void registerClass(MemorySegment instance) throws Throwable {
        if (!REGISTERED.compareAndSet(false, true)) {
            return;
        }
        MethodHandle target = MethodHandles.lookup().findStatic(WindowsTray.class, "wndProc",
                MethodType.methodType(long.class, MemorySegment.class, int.class, long.class, long.class));
        MemorySegment proc = LINKER.upcallStub(target,
                FunctionDescriptor.of(JAVA_LONG, ADDRESS, JAVA_INT, JAVA_LONG, JAVA_LONG), Arena.global());
        MemorySegment wc = Arena.global().allocate(WNDCLASSEX_SIZE);
        wc.set(JAVA_INT, 0, WNDCLASSEX_SIZE);
        wc.set(ADDRESS, 8, proc);
        wc.set(ADDRESS, 24, instance);
        wc.set(ADDRESS, 64, Arena.global().allocateFrom(CLASS_NAME, StandardCharsets.UTF_16LE));
        short atom = (short) REGISTER_CLASS.invokeExact(wc);
        if (atom == 0) {
            REGISTERED.set(false);
            throw new IllegalStateException("RegisterClassExW failed for " + CLASS_NAME);
        }
        taskbarCreated = (int) REGISTER_MESSAGE.invokeExact(
                Arena.global().allocateFrom("TaskbarCreated", StandardCharsets.UTF_16LE));
    }

    private static MethodHandle fn(SymbolLookup lib, String name, FunctionDescriptor fd) {
        return LINKER.downcallHandle(lib.find(name).orElseThrow(() -> new UnsatisfiedLinkError(name)), fd);
    }

    private static int call(MethodHandle h, Object... args) {
        try {
            Object r = h.invokeWithArguments(args);
            return r instanceof Integer i ? i : 0;
        } catch (Throwable t) {
            return 0;
        }
    }
}
