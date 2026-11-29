package dev.vexelray.maistro.macos;

import dev.vexelray.maistro.spi.Detacher;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * {@link Detacher} on macOS, which has no {@code setsid(1)}: the command with its output nowhere and its input closed.
 * Once its caller exits it has no parent in the tree that started it, but it stays in its caller's session, so a
 * terminal's hang-up reaches it. A {@code setsid(2)} through the foreign function API would close that; nothing here
 * runs on macOS yet.
 */
public final class MacosDetacher implements Detacher {

    @Override
    public Started start(List<String> command, Path cwd) throws IOException {
        Process p = new ProcessBuilder(command)
                .directory(cwd.toFile())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
        p.getOutputStream().close();
        return new Started(p.pid(), "started in this process's session, so a terminal's hang-up reaches it");
    }
}
