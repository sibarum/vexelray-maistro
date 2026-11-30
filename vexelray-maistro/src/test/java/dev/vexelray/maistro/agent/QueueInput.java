package dev.vexelray.maistro.agent;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.LinkedBlockingQueue;

/** A blocking input stream fed chunk by chunk; an empty chunk is the end. For a test's stand-in process. */
public final class QueueInput extends InputStream {
    private final LinkedBlockingQueue<byte[]> chunks = new LinkedBlockingQueue<>();
    private byte[] current = new byte[0];
    private int pos;
    private boolean eof;

    public void feed(String text) {
        chunks.add(text.getBytes(StandardCharsets.UTF_8));
    }

    public void end() {
        chunks.add(new byte[0]);
    }

    @Override
    public int read() {
        while (pos >= current.length) {
            if (eof) {
                return -1;
            }
            try {
                current = chunks.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return -1;
            }
            pos = 0;
            if (current.length == 0) {
                eof = true;
                return -1;
            }
        }
        return current[pos++] & 0xff;
    }

    @Override
    public int read(byte[] b, int off, int len) {
        if (len == 0) {
            return 0;
        }
        int c = read();
        if (c < 0) {
            return -1;
        }
        b[off] = (byte) c;
        int n = 1;
        while (n < len && pos < current.length) {
            b[off + n++] = current[pos++];
        }
        return n;
    }
}
