package dev.vexelray.maistro.assets;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A session's assets, in the order they were added (docs/sessions.md, <i>Assets</i>). An immutable value: each change
 * returns a new list. Each address is in it at most once.
 */
public record Assets(List<Asset> entries) {

    public static final Assets NONE = new Assets(List.of());

    public Assets {
        entries = List.copyOf(entries);
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    /** The entry at {@code address}, if there is one. */
    public Optional<Asset> find(String address) {
        for (Asset a : entries) {
            if (a.address().equals(address)) {
                return Optional.of(a);
            }
        }
        return Optional.empty();
    }

    /** With {@code asset}: in the place of the entry at its address if there is one, else at the end. */
    public Assets with(Asset asset) {
        List<Asset> next = new ArrayList<>(entries.size() + 1);
        boolean replaced = false;
        for (Asset a : entries) {
            if (a.address().equals(asset.address())) {
                next.add(asset);
                replaced = true;
            } else {
                next.add(a);
            }
        }
        if (!replaced) {
            next.add(asset);
        }
        return new Assets(next);
    }

    /** Without the entry at {@code address}; unchanged if there is none. */
    public Assets without(String address) {
        List<Asset> next = new ArrayList<>(entries);
        return next.removeIf(a -> a.address().equals(address)) ? new Assets(next) : this;
    }

    /** With the entry at {@code address} saying {@code note}; unchanged if there is none. */
    public Assets noted(String address, String note) {
        return find(address).map(a -> with(a.withNote(note))).orElse(this);
    }

    /** The folders, in order: what each strand's Claude Code is given as {@code --add-dir}. */
    public List<String> folders() {
        List<String> out = new ArrayList<>();
        for (Asset a : entries) {
            if (a.kind().isFolder()) {
                out.add(a.address());
            }
        }
        return out;
    }

    /**
     * What the agent is told of them, appended to its system prompt; empty when there are none. A folder's line says
     * it may be changed; the rest are for reading, with the tools.
     */
    public String prompt() {
        if (entries.isEmpty()) {
            return "";
        }
        StringBuilder b = new StringBuilder("The session's assets, which the human keeps in Maistro's context pane: "
                + "what this conversation works on. You may change things in a folder or repository here, as in "
                + "the working folder; the rest are for reading, with your tools.");
        for (Asset a : entries) {
            b.append("\n- ").append(a.line());
        }
        return b.toString();
    }
}
