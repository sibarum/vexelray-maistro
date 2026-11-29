package dev.vexelray.maistro;

import dev.vexelray.maistro.archive.ConversationFiles;
import dev.vexelray.maistro.archive.Summary;
import sibarum.atchung.Sender;
import sibarum.probe.Log;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * The saved conversations, as the window reads them: the list Ctrl+O shows, and the one picked from it to resume.
 * The session host writes them ({@code host/Keeper}), each time its session comes to rest and once more as it ends, so
 * a window never does (docs/sessions.md, slice 2b). Reading is a job's ({@link ListConversations},
 * {@link ReadConversation}), never the GUI thread's.
 */
final class Archive {

    private static final Log LOG = Log.of("vexelray-maistro.archive");

    private final Path dir;
    private final Sender<Work.ListAll> lists;
    private final Sender<Work.Read> reads;

    Archive(Path dir, Sender<Work.ListAll> lists, Sender<Work.Read> reads) {
        this.dir = dir;
        this.lists = lists;
        this.reads = reads;
    }

    /** The folder the files are in. */
    Path dir() {
        return dir;
    }

    /** Ask for every saved conversation; the {@link ListConversations} job answers with {@link Work.Listed}. */
    void list() {
        lists.send(new Work.ListAll(dir));
    }

    /** Ask for conversation {@code id}; the {@link ReadConversation} job answers with {@link Work.Loaded}. */
    void load(String id) {
        reads.send(new Work.Read(dir, id));
    }

    /** The file conversation {@code id} is kept in. */
    Path file(String id) {
        return ConversationFiles.file(dir, id);
    }

    /** Every conversation in {@code dir}, newest first. A file that does not read is left out, and logged. */
    static List<Summary> summaries(Path dir) {
        return ConversationFiles.summaries(dir);
    }

    /** {@link #summaries(Path)} of this archive's folder. */
    List<Summary> summaries() {
        return summaries(dir);
    }

    /** Conversation {@code r.id()}'s text, or why it could not be read. */
    static Work.Loaded read(Work.Read r) {
        try {
            return new Work.Loaded(r.id(), ConversationFiles.read(r.dir(), r.id()), "");
        } catch (IOException e) {
            LOG.warn("could not read conversation {}", ConversationFiles.file(r.dir(), r.id()), e);
            return new Work.Loaded(r.id(), "", "Could not open that conversation: " + e.getMessage());
        }
    }
}
