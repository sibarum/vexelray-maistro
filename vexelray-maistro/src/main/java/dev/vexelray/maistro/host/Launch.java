package dev.vexelray.maistro.host;

/**
 * What starting a strand's Claude Code needs, from settings: an empty string is "not set".
 *
 * @param claude         the CLI's path; empty looks on {@code PATH}, then in the Claude desktop app's copy
 * @param model          {@code --model}
 * @param permissionMode {@code --permission-mode}
 * @param cwd            where the agent works; empty for the host's own working directory
 */
public record Launch(String claude, String model, String permissionMode, String cwd) {

    public Launch {
        claude = claude == null ? "" : claude;
        model = model == null ? "" : model;
        permissionMode = permissionMode == null ? "" : permissionMode;
        cwd = cwd == null ? "" : cwd;
    }
}
