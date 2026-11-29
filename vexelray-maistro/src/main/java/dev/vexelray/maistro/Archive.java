package dev.vexelray.maistro;

import dev.vexelray.maistro.archive.ConversationFiles;
import dev.vexelray.maistro.archive.Summary;
import sibarum.atchung.Sender;

import java.nio.file.Path;
import java.util.List;

/**
 * The conversations as the window lists them for Ctrl+O: one session folder each under {@code sessions}
 * (docs/sessions.md, slice 3b), each saying whether its host runs. The session hosts write them
 * ({@code host/Keeper}), never the window, and picking one opens its host ({@link Client#openConversation}) rather
 * than reading its file here. Listing is a job's ({@link ListConversations}), never the GUI thread's.
 */
final class Archive {

    private final Path sessions;
    private final Path old;
    private final Sender<Work.ListAll> lists;

    /**
     * @param sessions the session folders
     * @param old      where conversations were saved before session folders, moved in as the list is read
     */
    Archive(Path sessions, Path old, Sender<Work.ListAll> lists) {
        this.sessions = sessions;
        this.old = old;
        this.lists = lists;
    }

    /** The folder the session folders are in. */
    Path dir() {
        return sessions;
    }

    /** Ask for every conversation; the {@link ListConversations} job answers with {@link Work.Listed}. */
    void list() {
        lists.send(new Work.ListAll(old, sessions));
    }

    /** The file conversation {@code id} is kept in. */
    Path file(String id) {
        return ConversationFiles.file(sessions, id);
    }

    /** Every conversation under {@code sessions}, newest first, saying nothing of hosts. */
    List<Summary> summaries() {
        return ConversationFiles.summaries(sessions);
    }
}
