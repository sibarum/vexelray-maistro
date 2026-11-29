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
 * The saved conversations on disk, one session folder each (docs/sessions.md, slice 3b):
 * {@code ~/.maistro/sessions/<conversation id>/conversation.json} ({@link ConversationCodec}), beside the files of the
 * session host running it, if one is. The host writes its own folder's ({@code host/Keeper}); a window lists them all
 * (Ctrl+O). Blocking: never on the GUI thread or under a lock anything waits on.
 */
public final class ConversationFiles {

    private static final Log LOG = Log.of("vexelray-maistro.archive");

    /** The conversation's file in its session folder. */
    public static final String FILE = "conversation.json";

    private ConversationFiles() {
    }

    /** The session folder of conversation {@code id}. */
    public static Path folder(Path sessions, String id) {
        return sessions.resolve(id);
    }

    /** The file conversation {@code id} is kept in. */
    public static Path file(Path sessions, String id) {
        return folder(sessions, id).resolve(FILE);
    }

    /**
     * Write the conversation of session folder {@code folder} as {@code json}, beside its name and moved over it, so a
     * crash leaves the old file or the new one, never half of one.
     */
    public static void write(Path folder, String json) throws IOException {
        Path target = folder.resolve(FILE);
        Path temp = folder.resolve(FILE + ".tmp");
        Files.createDirectories(folder);
        Files.writeString(temp, json, StandardCharsets.UTF_8);
        move(temp, target);
    }

    private static void move(Path from, Path to) throws IOException {
        try {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** The conversation kept in session folder {@code folder}, if it has one. */
    public static java.util.Optional<String> read(Path folder) throws IOException {
        Path f = folder.resolve(FILE);
        return Files.exists(f) ? java.util.Optional.of(Files.readString(f, StandardCharsets.UTF_8))
                : java.util.Optional.empty();
    }

    /**
     * Every conversation under {@code sessions}, one per folder, newest first. A folder with no conversation yet (a
     * host started on nothing said) is left out; a file that does not read is left out, and logged.
     */
    public static List<Summary> summaries(Path sessions) {
        List<Summary> out = new ArrayList<>();
        if (!Files.isDirectory(sessions)) {
            return out;
        }
        try (DirectoryStream<Path> folders = Files.newDirectoryStream(sessions, Files::isDirectory)) {
            for (Path folder : folders) {
                Path f = folder.resolve(FILE);
                if (!Files.exists(f)) {
                    continue;
                }
                try {
                    out.add(Summary.of(ConversationCodec.decode(Files.readString(f, StandardCharsets.UTF_8))));
                } catch (IOException | IllegalArgumentException e) {
                    LOG.warn("could not read conversation {}", f, e);
                }
            }
        } catch (IOException e) {
            LOG.warn("could not list conversations in {}", sessions, e);
        }
        out.sort(Summary.NEWEST_FIRST);
        return out;
    }

    /**
     * Move the conversations saved before session folders ({@code old}, one {@code <id>.json} each) into
     * {@code sessions}, each into its own folder. A file whose folder already has a conversation is left where it is,
     * and logged: nothing is ever written over. Safe to run again, and from two processes at once.
     *
     * @return how many were moved
     */
    public static int migrate(Path old, Path sessions) {
        if (!Files.isDirectory(old)) {
            return 0;
        }
        int moved = 0;
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> found = Files.newDirectoryStream(old, "*.json")) {
            found.forEach(files::add);
        } catch (IOException e) {
            LOG.warn("could not list {} to move it into session folders", old, e);
            return 0;
        }
        for (Path f : files) {
            String name = f.getFileName().toString();
            String id = name.substring(0, name.length() - ".json".length());
            Path target = file(sessions, id);
            try {
                Files.createDirectories(target.getParent());
                // No REPLACE_EXISTING: a conversation already in the folder wins, and this file stays put.
                Files.move(f, target);
                moved++;
            } catch (java.nio.file.FileAlreadyExistsException e) {
                LOG.warn("{} has a conversation already; {} is left where it is", target.getParent(), f);
            } catch (java.nio.file.NoSuchFileException e) {
                // Moved meanwhile, by another window doing the same.
            } catch (IOException e) {
                LOG.warn("could not move {} into its session folder", f, e);
            }
        }
        if (moved > 0) {
            LOG.info("moved {} saved conversations from {} into session folders under {}", moved, old, sessions);
        }
        return moved;
    }
}
