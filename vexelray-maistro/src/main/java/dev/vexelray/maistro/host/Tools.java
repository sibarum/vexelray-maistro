package dev.vexelray.maistro.host;

import dev.vexelray.gui.core.app.AppHome;
import dev.vexelray.maistro.spi.FileNames;
import dev.vexelray.maistro.tools.AppTools;
import dev.vexelray.maistro.tools.Apps;
import dev.vexelray.maistro.tools.McpServer;
import dev.vexelray.maistro.tools.SessionDesk;
import dev.vexelray.maistro.tools.SessionTools;
import dev.vexelray.maistro.tools.Toolset;
import dev.vexelray.maistro.tools.files.FileTools;
import dev.vexelray.maistro.tools.files.Paths;

import java.nio.file.Path;
import java.util.List;

/** The tools a host gives its agents, wherever the host runs. */
public final class Tools {

    private Tools() {
    }

    /**
     * The tools Maistro gives the agent, served by the host over the CLI's own pipes, one MCP server per toolset
     * (docs/agent-tools.md): {@code maistro}, which looks at the other running VexelRay applications
     * ({@link AppTools}); {@code maistro-fs}, which reads files and folders ({@link FileTools}), relative paths
     * taken from {@code cwd} as the agent's are; and {@code maistro-session}, which reads and changes the session's
     * assets through {@code desk} ({@link SessionTools}). Those that only read run without asking; adding and
     * taking out an asset ask. Their config file is {@code config}; the pictures {@code shot} passes through live under the application's home. Nothing is
     * written until a process starts.
     *
     * @param app    the application's name, which names its home
     * @param cwd    where the agent works; empty for this process's working directory
     * @param desk   where the session's assets and data are changed: its host
     * @param config the CLI's {@code --mcp-config} file: the session's own, so two hosts never write one file
     */
    public static Toolset standard(String app, String cwd, SessionDesk desk, Path config) {
        AppHome home = AppHome.of(app);
        AppTools apps = new AppTools(Apps.LOCAL, home.file("shots"));
        Path working = (cwd.isBlank() ? Path.of("") : Path.of(cwd)).toAbsolutePath().normalize();
        FileTools files = new FileTools(new Paths(FileNames.current(), working));
        return new Toolset(List.of(new McpServer("maistro", app, apps.tools()),
                new McpServer("maistro-fs", app, files.tools()),
                new McpServer("maistro-session", app, new SessionTools(desk).tools())), config);
    }
}
