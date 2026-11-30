package dev.vexelray.maistro.assets;

import dev.vexelray.maistro.spi.FileNames;
import dev.vexelray.maistro.tools.files.Paths;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Locale;

/**
 * What an address someone typed or the agent gave names, checked against the disk: the session host's, since it is
 * the side whose disk the agent works on. A web address is an {@code http} or {@code https} URL with a host; anything
 * else is a path, absolute or relative to the working folder, that must exist. A path is kept as its real path, so
 * two spellings of one folder are one asset.
 *
 * @param names   this OS's rules for paths
 * @param working the session's working folder, absolute
 */
public record AssetCheck(FileNames names, Path working) {

    /**
     * What an address turned out to be.
     *
     * @param kind    what it names; null when refused
     * @param address where it is, as the asset is to be listed; empty when refused
     * @param problem why it was refused, in words; empty when it was not
     */
    public record Found(Asset.Kind kind, String address, String problem) {

        public boolean ok() {
            return kind != null;
        }

        static Found refused(String why) {
            return new Found(null, "", why);
        }
    }

    /** What {@code given} names. Touches the disk: never on a thread whose time is the frame's. */
    public Found check(String given) {
        String g = unquoted(given == null ? "" : given.strip());
        if (g.isEmpty()) {
            return Found.refused("Say a folder, a file or a web address.");
        }
        String lower = g.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return url(g);
        }
        Paths.Resolved r = new Paths(names, working).resolve(g);
        if (!r.ok()) {
            return Found.refused("Not a path: " + r.problem() + ".");
        }
        Path p = r.path();
        if (!Files.exists(p)) {
            return Found.refused("There is nothing at " + p + ".");
        }
        Path real;
        try {
            real = p.toRealPath();
        } catch (IOException e) {
            return Found.refused("Could not read " + p + ": " + e.getMessage());
        }
        if (Files.isDirectory(real)) {
            // A worktree's .git is a file, a clone's a folder: either way it is a repository.
            boolean repository = Files.exists(real.resolve(".git"), LinkOption.NOFOLLOW_LINKS);
            return new Found(repository ? Asset.Kind.REPOSITORY : Asset.Kind.FOLDER, real.toString(), "");
        }
        return new Found(Asset.Kind.FILE, real.toString(), "");
    }

    private static Found url(String g) {
        try {
            URI u = new URI(g);
            if (u.getHost() == null || u.getHost().isBlank()) {
                return Found.refused("A web address needs a host: " + g);
            }
            return new Found(Asset.Kind.URL, u.toString(), "");
        } catch (URISyntaxException e) {
            return Found.refused("Not a web address: " + e.getReason() + ".");
        }
    }

    /** A path pasted with the quotes a shell or Explorer's Copy as path puts round it, without them. */
    private static String unquoted(String s) {
        if (s.length() >= 2 && (s.startsWith("\"") && s.endsWith("\"") || s.startsWith("'") && s.endsWith("'"))) {
            return s.substring(1, s.length() - 1).strip();
        }
        return s;
    }
}
