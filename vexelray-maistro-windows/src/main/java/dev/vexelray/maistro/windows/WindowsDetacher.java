package dev.vexelray.maistro.windows;

import dev.vexelray.maistro.spi.Detacher;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;

/**
 * {@link Detacher} on Windows: {@code CreateProcessW} through the foreign function API, so the process starts outside any
 * job this one is in ({@code CREATE_BREAKAWAY_FROM_JOB}), with no console ({@code DETACHED_PROCESS}) and in a process
 * group of its own, so a Ctrl+C in the terminal that started the window never reaches it. {@link ProcessBuilder} can
 * do none of these. The call is {@code ConPty}'s (vex-suite-common-pty-windows) without the pseudoconsole.
 *
 * <p>A job that does not allow breaking away refuses the first flag, and the process is then started inside it, as
 * the only way it can be: it then ends when that job is closed, which the {@link Started#note} says.
 */
public final class WindowsDetacher implements Detacher {

    private static final Linker LINKER = Linker.nativeLinker();
    private static final SymbolLookup K32 = SymbolLookup.libraryLookup("kernel32.dll", Arena.global());

    private static final MethodHandle CREATE_PROCESS = fn("CreateProcessW",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS,
                    ADDRESS, ADDRESS, ADDRESS));
    private static final MethodHandle CLOSE_HANDLE = fn("CloseHandle", FunctionDescriptor.of(JAVA_INT, ADDRESS));

    private static final int DETACHED_PROCESS = 0x00000008;
    private static final int CREATE_NEW_PROCESS_GROUP = 0x00000200;
    private static final int CREATE_BREAKAWAY_FROM_JOB = 0x01000000;

    /** {@code sizeof(STARTUPINFOW)} on x64. */
    private static final int STARTUPINFO_SIZE = 104;
    /** {@code sizeof(PROCESS_INFORMATION)} on x64: two handles, then two {@code DWORD} ids. */
    private static final int PROCESS_INFORMATION_SIZE = 24;
    private static final int PROCESS_ID_OFFSET = 16;

    @Override
    public Started start(List<String> command, Path cwd) throws IOException {
        String line = WindowsCommandLine.join(command);
        int flags = DETACHED_PROCESS | CREATE_NEW_PROCESS_GROUP;
        long pid = create(line, cwd, flags | CREATE_BREAKAWAY_FROM_JOB);
        if (pid >= 0) {
            return new Started(pid, "");
        }
        pid = create(line, cwd, flags);
        if (pid < 0) {
            throw new IOException("CreateProcessW failed for " + line);
        }
        return new Started(pid, "this process's job does not let a child break away, so it was started inside it, "
                + "and ends when that job is closed");
    }

    /** The new process's pid, or -1 if {@code CreateProcessW} refused. */
    private static long create(String line, Path cwd, int flags) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment si = a.allocate(STARTUPINFO_SIZE);
            si.set(JAVA_INT, 0, STARTUPINFO_SIZE);
            MemorySegment pi = a.allocate(PROCESS_INFORMATION_SIZE);
            // CreateProcessW may write to its command line, so it is a buffer of this arena's, not a constant.
            MemorySegment cmd = a.allocateFrom(line, StandardCharsets.UTF_16LE);
            MemorySegment dir = a.allocateFrom(cwd.toAbsolutePath().toString(), StandardCharsets.UTF_16LE);
            int ok = call(CREATE_PROCESS, MemorySegment.NULL, cmd, MemorySegment.NULL, MemorySegment.NULL, 0, flags,
                    MemorySegment.NULL, dir, si, pi);
            if (ok == 0) {
                return -1;
            }
            long pid = Integer.toUnsignedLong(pi.get(JAVA_INT, PROCESS_ID_OFFSET));
            call(CLOSE_HANDLE, pi.get(ADDRESS, 0));
            call(CLOSE_HANDLE, pi.get(ADDRESS, 8));
            return pid;
        }
    }

    private static MethodHandle fn(String name, FunctionDescriptor fd) {
        return LINKER.downcallHandle(K32.find(name).orElseThrow(() -> new UnsatisfiedLinkError(name)), fd);
    }

    private static int call(MethodHandle h, Object... args) {
        try {
            return (int) h.invokeWithArguments(args);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }
}
