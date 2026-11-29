package dev.vexelray.maistro.windows;

import java.util.List;

/**
 * A command as the one string {@code CreateProcessW} takes, quoted so that the C runtime's {@code argv} parsing (and
 * {@code CommandLineToArgvW}) gives back exactly the arguments: an argument with a space, a tab or a quote in it, or an
 * empty one, is put in quotes; a quote inside is {@code \"}, and the backslashes just before a quote, or before the
 * closing quote, are doubled. Backslashes anywhere else are themselves.
 */
public final class WindowsCommandLine {

    private WindowsCommandLine() {
    }

    /** {@code command}, program first, as one command line. */
    public static String join(List<String> command) {
        StringBuilder sb = new StringBuilder();
        for (String arg : command) {
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            quote(sb, arg);
        }
        return sb.toString();
    }

    static void quote(StringBuilder sb, String arg) {
        if (!arg.isEmpty() && arg.chars().noneMatch(c -> c == ' ' || c == '\t' || c == '\n' || c == 0x0B || c == '"')) {
            sb.append(arg);
            return;
        }
        sb.append('"');
        int backslashes = 0;
        for (int i = 0; i < arg.length(); i++) {
            char c = arg.charAt(i);
            if (c == '\\') {
                backslashes++;
                continue;
            }
            sb.append("\\".repeat(c == '"' ? backslashes * 2 + 1 : backslashes));
            backslashes = 0;
            sb.append(c);
        }
        sb.append("\\".repeat(backslashes * 2));
        sb.append('"');
    }
}
