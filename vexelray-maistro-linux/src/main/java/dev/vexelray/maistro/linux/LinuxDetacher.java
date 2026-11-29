package dev.vexelray.maistro.linux;

import dev.vexelray.maistro.spi.Detacher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * {@link Detacher} on Linux: the command under {@code setsid(1)}, util-linux's, in a session of its own, so no
 * terminal's hang-up reaches it, with its output nowhere and its input closed. {@code setsid} only forks when its
 * caller leads a process group, which a child of the JVM does not, so the pid returned is the command's own.
 */
public final class LinuxDetacher implements Detacher {

    @Override
    public Started start(List<String> command, Path cwd) throws IOException {
        List<String> full = new ArrayList<>();
        String note = "";
        Path setsid = Files.isExecutable(Path.of("/usr/bin/setsid")) ? Path.of("/usr/bin/setsid")
                : Path.of("/bin/setsid");
        if (Files.isExecutable(setsid)) {
            full.add(setsid.toString());
        } else {
            note = "there is no setsid, so it shares this process's session, and a terminal's hang-up reaches it";
        }
        full.addAll(command);
        Process p = new ProcessBuilder(full)
                .directory(cwd.toFile())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
        p.getOutputStream().close();
        return new Started(p.pid(), note);
    }
}
