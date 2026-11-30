package dev.vexelray.maistro.agent;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * A CLI stand-in for tests: records stdin lines, answers each with whatever {@code responder} feeds to stdout. Any
 * package's test can start an {@link AgentSession} on it through {@link #launcher()}.
 */
public final class FakeProcess implements AgentProcess {
    public final QueueInput out = new QueueInput();
    public final QueueInput err = new QueueInput();
    public final List<String> received = new CopyOnWriteArrayList<>();
    final CountDownLatch ended = new CountDownLatch(1);
    volatile int exitCode;
    public volatile boolean destroyed;
    public volatile boolean stdinClosed;
    public volatile Consumer<String> responder = line -> { };
    public boolean exitOnStdinClose;

    private final OutputStream in = new OutputStream() {
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream();

        @Override
        public synchronized void write(int b) {
            if (b == '\n') {
                String line = buf.toString(StandardCharsets.UTF_8);
                buf.reset();
                received.add(line);
                responder.accept(line);
            } else {
                buf.write(b);
            }
        }

        @Override
        public void close() {
            stdinClosed = true;
            if (exitOnStdinClose) {
                exit(0);
            }
        }
    };

    public void exit(int code) {
        exitCode = code;
        out.end();
        err.end();
        ended.countDown();
    }

    @Override
    public OutputStream stdin() {
        return in;
    }

    @Override
    public InputStream stdout() {
        return out;
    }

    @Override
    public InputStream stderr() {
        return err;
    }

    @Override
    public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
        return ended.await(timeout, unit);
    }

    @Override
    public int exitCode() {
        return exitCode;
    }

    @Override
    public void destroyTree() {
        if (ended.getCount() > 0) {
            destroyed = true;
            exit(137);
        }
    }

    /** A launcher that starts this stand-in, whatever the command. */
    public AgentProcess.Launcher launcher() {
        return (command, workingDir, environment) -> this;
    }
}
