package dev.vexelray.maistro.host;

import sibarum.probe.Log;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * When the fork that keeps the lists current runs (docs/sessions.md, <i>When it runs</i>): once the conversation has
 * rested {@code rest} after a turn of the main strand, or straight away once {@code every} turns have ended without
 * one. A fork after each turn about doubles a short conversation's cost; one at rest reads the turns since the last
 * together, and is still read from the prompt cache if {@code rest} is well inside the cache's life.
 *
 * @param rest  how long after a turn ends, with no new message, a fork runs; zero for one after every turn
 * @param every how many turns may end without a fork before one runs at once; at least 1
 */
record Pacing(Duration rest, int every) {

    private static final Log LOG = Log.of("vexelray-maistro.fork");

    /** Three minutes' rest, inside the five minutes the prompt cache lasts from its last use; at most four turns. */
    static final Pacing AT_REST = new Pacing(Duration.ofMinutes(3), 4);

    /** A fork after every turn, as 7a ran: for measuring against, and for tests. */
    static final Pacing EACH_TURN = new Pacing(Duration.ZERO, 1);

    Pacing {
        rest = rest == null || rest.isNegative() ? Duration.ZERO : rest;
        every = Math.max(1, every);
    }

    /** Whether a turn that leaves {@code behind} turns without a fork runs one now rather than at rest. */
    boolean now(int behind) {
        return rest.isZero() || behind >= every;
    }

    /**
     * The pacing {@code -Dmaistro.fork.rest} (a length such as {@code 90s}, {@code 3m} or {@code 0s}) and
     * {@code -Dmaistro.fork.every} say, each {@link #AT_REST}'s where it says none or one that does not read.
     */
    static Pacing fromProperties() {
        return new Pacing(length(System.getProperty("maistro.fork.rest", ""), AT_REST.rest),
                count(System.getProperty("maistro.fork.every", ""), AT_REST.every));
    }

    /** {@code 90s}, {@code 3m}, {@code 500ms}, or an ISO-8601 duration; {@code otherwise} if it is none of them. */
    static Duration length(String said, Duration otherwise) {
        String s = said.strip().toLowerCase(java.util.Locale.ROOT);
        if (s.isEmpty()) {
            return otherwise;
        }
        try {
            if (s.startsWith("p")) {
                return Duration.parse(said.strip());
            }
            if (s.endsWith("ms")) {
                return Duration.ofMillis(Long.parseLong(s.substring(0, s.length() - 2)));
            }
            if (s.endsWith("s")) {
                return Duration.ofSeconds(Long.parseLong(s.substring(0, s.length() - 1)));
            }
            if (s.endsWith("m")) {
                return Duration.ofMinutes(Long.parseLong(s.substring(0, s.length() - 1)));
            }
        } catch (RuntimeException e) {
            // not a number before its unit: said below, as one with no unit is
        }
        LOG.warn("maistro.fork.rest={} is not a length; resting {}", said, otherwise);
        return otherwise;
    }

    private static int count(String said, int otherwise) {
        if (said.isBlank()) {
            return otherwise;
        }
        try {
            return Integer.parseInt(said.strip());
        } catch (NumberFormatException e) {
            LOG.warn("maistro.fork.every={} is not a number; {} it is", said, otherwise);
            return otherwise;
        }
    }

    /** Runs a task once, later; what a test stands in for, to run it when it chooses. */
    interface Later extends AutoCloseable {

        /** Run {@code task} after {@code delay}; what is returned cancels it, if it has not begun. */
        Runnable after(Duration delay, Runnable task);

        @Override
        void close();

        /** On a virtual thread of its own. */
        static Later timer() {
            ScheduledExecutorService s = Executors.newSingleThreadScheduledExecutor(
                    Thread.ofVirtual().name("maistro-fork-rest").factory());
            return new Later() {
                @Override
                public Runnable after(Duration delay, Runnable task) {
                    try {
                        ScheduledFuture<?> f = s.schedule(task, delay.toMillis(), TimeUnit.MILLISECONDS);
                        return () -> f.cancel(false);
                    } catch (java.util.concurrent.RejectedExecutionException closed) {
                        return () -> { };
                    }
                }

                @Override
                public void close() {
                    s.shutdownNow();
                }
            };
        }
    }
}
