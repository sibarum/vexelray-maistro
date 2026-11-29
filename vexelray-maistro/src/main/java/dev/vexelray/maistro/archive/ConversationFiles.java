package dev.vexelray.maistro.archive;

import sibarum.probe.Log;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * The saved conversations on disk: one JSON file per conversation ({@link ConversationCodec}) in one folder,
 * {@code ~/.maistro/conversations}. The session host writes them ({@code host/Keeper}); a window lists and reads them
 * (Ctrl+O). Blocking: never on the GUI thread or under a lock anything waits on.
 */
public final class ConversationFiles {

    private static final Log LOG = Log.of("vexelray-maistro.archive");

    private ConversationFiles() {
    }

    /** The file conversation {@code id} is kept in. */
    public static Path file(Path dir, String id) {
        return dir.resolve(id + ".json");
    }

    /**
     * Write conversation {@code id} as {@code json}, beside its name and moved over it, so a crash leaves the old file
     * or the new one, never half of one.
     */
    public static void write(Path dir, String id, String json) throws IOException {
        Path target = file(dir, id);
        Path temp = dir.resolve(id + ".json.tmp");
        Files.createDirectories(dir);
        Files.writeString(temp, json, StandardCharsets.UTF_8);
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** Conversation {@code id}'s text. */
    public static String read(Path dir, String id) throws IOException {
        return Files.readString(file(dir, id), StandardCharsets.UTF_8);
    }

    /** Every conversation in {@code dir}, newest first. A file that does not read is left out, and logged. */
    public static List<Summary> summaries(Path dir) {
        List<Summary> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return out;
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "*.json")) {
            for (Path f : files) {
                try {
                    out.add(Summary.of(ConversationCodec.decode(Files.readString(f, StandardCharsets.UTF_8))));
                } catch (IOException | IllegalArgumentException e) {
                    LOG.warn("could not read conversation {}", f, e);
                }
            }
        } catch (IOException e) {
            LOG.warn("could not list conversations in {}", dir, e);
        }
        out.sort(Summary.NEWEST_FIRST);
        return out;
    }
}
