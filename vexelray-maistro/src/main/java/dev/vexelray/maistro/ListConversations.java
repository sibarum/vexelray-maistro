package dev.vexelray.maistro;

import dev.vexelray.framework.api.Job;
import dev.vexelray.maistro.archive.ConversationFiles;
import dev.vexelray.maistro.archive.Summary;
import dev.vexelray.maistro.host.HostDiscovery;

import java.util.ArrayList;
import java.util.List;

/**
 * Lists the conversations for Ctrl+O, on the job lane: each session folder's, with whether its host is running (its
 * lock held), the running ones first. The conversations saved before session folders are moved into them first. A
 * file that does not read is left out, and logged.
 */
@Job
public final class ListConversations {

    public Work.Listed run(Work.ListAll l) {
        ConversationFiles.migrate(l.old(), l.sessions());
        List<Summary> rows = new ArrayList<>();
        for (Summary s : ConversationFiles.summaries(l.sessions())) {
            rows.add(s.running(HostDiscovery.read(ConversationFiles.folder(l.sessions(), s.id())).isPresent()));
        }
        rows.sort(Summary.LISTED);
        return new Work.Listed(rows);
    }
}
