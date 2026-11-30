package dev.vexelray.maistro.data;

import dev.vexelray.maistro.agent.Json;
import dev.vexelray.maistro.agent.JsonException;
import sibarum.probe.Log;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Where a session's data is kept: {@code data.jsonl} in its folder, one {@link Change} a line, in the order made
 * (docs/sessions.md, <i>Session data</i>). Only appended to, so every change can be seen and undone; the data is the
 * lines folded ({@link SessionData#fold}). The session host is its only writer, one change at a time.
 */
public final class DataFile {

    private static final Log LOG = Log.of("vexelray-maistro.data");

    /** The file's name in a session folder. */
    public static final String FILE = "data.jsonl";

    /** For a host that keeps nothing (a test): nothing is read, and what is written goes nowhere. */
    public static final DataFile NONE = new DataFile(null);

    private final Path file;

    private DataFile(Path file) {
        this.file = file;
    }

    /** The data kept in session folder {@code folder}. */
    public static DataFile in(Path folder) {
        return new DataFile(folder.resolve(FILE));
    }

    /**
     * Every change kept, in order: none when there is no file yet. A line that does not read (cut short by a crash,
     * or written by a later build) is skipped and logged, and the rest are kept.
     */
    public List<Change> read() throws IOException {
        List<Change> out = new ArrayList<>();
        if (file == null) {
            return out;
        }
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (NoSuchFileException e) {
            return out;
        }
        int n = 0;
        for (String line : lines) {
            n++;
            if (line.isBlank()) {
                continue;
            }
            Optional<Change> c;
            try {
                c = DataCodec.change(Json.parse(line));
            } catch (JsonException e) {
                c = Optional.empty();
            }
            if (c.isEmpty()) {
                LOG.warn("line {} of {} is not a change this build reads; skipped", n, file);
            } else {
                out.add(c.get());
            }
        }
        return out;
    }

    /** Add {@code c} to the end, as a line of its own. */
    public synchronized void append(Change c) throws IOException {
        if (file == null) {
            return;
        }
        Files.createDirectories(file.getParent());
        try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                StandardOpenOption.APPEND, StandardOpenOption.WRITE)) {
            w.write(DataCodec.change(c).toJson());
            w.write('\n');
        }
    }
}
