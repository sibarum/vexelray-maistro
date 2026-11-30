package dev.vexelray.maistro.host;

import dev.vexelray.maistro.agent.Json;
import dev.vexelray.maistro.agent.JsonException;
import dev.vexelray.maistro.agent.JsonValue;
import dev.vexelray.maistro.session.Forking;
import sibarum.probe.Log;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * What each fork of a session cost (docs/sessions.md, <i>The fork that keeps it current</i>): {@code forks.jsonl} in
 * its folder, a line for each fork run, so the cost can be measured on real conversations rather than guessed. Only
 * appended to, by the host's fork, one run at a time.
 */
final class ForkLog {

    private static final Log LOG = Log.of("vexelray-maistro.fork");

    /** The file's name in a session folder. */
    static final String FILE = "forks.jsonl";

    /** For a host that keeps nothing (a test). */
    static final ForkLog NONE = new ForkLog(null);

    private final Path file;

    private ForkLog(Path file) {
        this.file = file;
    }

    static ForkLog in(Path folder) {
        return new ForkLog(folder.resolve(FILE));
    }

    /**
     * One fork, as it ended.
     *
     * @param setup         how it was started ({@link Fork.Setup}'s label)
     * @param ok            whether it ended with a result
     * @param why           why not, or what it came to
     * @param changes       how many changes to the data it made
     * @param cost          what Claude Code said it cost, in US dollars
     * @param input         input tokens read afresh
     * @param cacheRead     input tokens read from the prompt cache
     * @param cacheCreation input tokens written to it
     * @param output        output tokens
     * @param durationMs    how long it ran, start to end
     */
    record Run(long at, String setup, boolean ok, String why, int changes, double cost, long input, long cacheRead,
               long cacheCreation, long output, long durationMs) {

        JsonValue toJson() {
            return JsonValue.Obj.builder().put("at", at).put("setup", setup).put("ok", ok).put("why", why)
                    .put("changes", changes).put("cost", cost).put("input", input).put("cacheRead", cacheRead)
                    .put("cacheCreation", cacheCreation).put("output", output).put("durationMs", durationMs)
                    .build();
        }
    }

    synchronized void append(Run r) {
        if (file == null) {
            return;
        }
        try {
            Files.createDirectories(file.getParent());
            try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND, StandardOpenOption.WRITE)) {
                w.write(r.toJson().toJson());
                w.write('\n');
            }
        } catch (IOException e) {
            LOG.warn("could not record a fork's cost in " + file, e);
        }
    }

    /** How many forks have run in this session and what they cost together: what a host carrying it on starts from. */
    Forking totals() {
        if (file == null) {
            return Forking.NONE;
        }
        int runs = 0;
        double cost = 0;
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    cost += Json.parse(line).get("cost").asDouble(0);
                    runs++;
                } catch (JsonException e) {
                    LOG.debug("a line of {} does not read; skipped", file);
                }
            }
        } catch (NoSuchFileException e) {
            return Forking.NONE;
        } catch (IOException e) {
            LOG.warn("could not read " + file, e);
            return Forking.NONE;
        }
        return new Forking(Forking.IDLE, "", runs, cost);
    }
}
