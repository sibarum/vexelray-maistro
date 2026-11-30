package dev.vexelray.maistro.tools;

import dev.vexelray.maistro.assets.AssetDesk;
import dev.vexelray.maistro.data.DataDesk;

/**
 * Where everything the {@code maistro-session} tools change is changed: the session's assets and its data. The
 * session host is one; its window's edits go through the same.
 */
public interface SessionDesk extends AssetDesk, DataDesk {
}
