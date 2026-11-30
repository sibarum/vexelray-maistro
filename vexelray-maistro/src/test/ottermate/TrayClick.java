import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * Chooses from a session host's notification-area icon without a pointer, for a check: finds the icon's hidden window
 * by class ({@code MaistroSessionTray}) and name ({@code maistro-session <conversation id>}), and posts it
 * {@code WM_COMMAND} with the item's number, which runs the item as choosing it from the menu does. Run as a single
 * source file:
 *
 * <pre>
 * java --enable-native-access=ALL-UNNAMED TrayClick.java &lt;conversation id&gt; find|open|stop|notice
 * </pre>
 *
 * {@code notice} posts the icon's callback message as clicking its notice does ({@code NIN_BALLOONUSERCLICK}), which
 * runs what the notice shown last was given. {@code find} only says whether the icon is there.
 * Exit 0 when the icon was found (and told), 1 when it was not.
 */
public class TrayClick {

    public static void main(String[] args) throws Throwable {
        if (args.length != 2) {
            System.err.println("usage: TrayClick <conversation id> find|open|stop|notice");
            System.exit(2);
        }
        Linker linker = Linker.nativeLinker();
        SymbolLookup user32 = SymbolLookup.libraryLookup("user32.dll", Arena.global());
        MethodHandle find = linker.downcallHandle(user32.find("FindWindowW").orElseThrow(),
                FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS));
        MethodHandle post = linker.downcallHandle(user32.find("PostMessageW").orElseThrow(),
                FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_LONG, JAVA_LONG));
        MemorySegment hwnd;
        try (Arena a = Arena.ofConfined()) {
            hwnd = (MemorySegment) find.invokeExact(a.allocateFrom("MaistroSessionTray", StandardCharsets.UTF_16LE),
                    a.allocateFrom("maistro-session " + args[0], StandardCharsets.UTF_16LE));
        }
        if (hwnd.address() == 0) {
            System.out.println("no icon for " + args[0]);
            System.exit(1);
        }
        long item = switch (args[1]) {
            case "open" -> 1;
            case "stop" -> 2;
            case "notice" -> 3;
            default -> 0;
        };
        if (item == 0) {
            System.out.println("icon found for " + args[0]);
            return;
        }
        int ok = args[1].equals("notice")
                ? (int) post.invokeExact(hwnd, 0x8000 + 1, 0L, (long) 0x0405) // WM_APP + 1, NIN_BALLOONUSERCLICK
                : (int) post.invokeExact(hwnd, 0x0111, item, 0L);
        System.out.println((ok != 0 ? "chose " : "could not choose ") + args[1] + " on the icon for " + args[0]);
        System.exit(ok != 0 ? 0 : 1);
    }
}
