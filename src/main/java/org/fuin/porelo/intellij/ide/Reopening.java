package org.fuin.porelo.intellij.ide;

import java.time.Duration;
import org.fuin.porelo.wire.LimitFactors;

/** How long a machine's stream that ended waits before it is opened again. */
final class Reopening {

    private static final Duration FIRST = Duration.ofSeconds(10);

    private static final Duration LONGEST = Duration.ofSeconds(60);

    private Duration next = FIRST;

    /** Starts over, since the stream delivered an answer. */
    synchronized void delivered() {
        next = FIRST;
    }

    /**
     * Returns how long to wait now; the wait after it is twice as long, up to a minute.
     *
     * @param machine The factors its daemon answered last.
     * @return The wait times its retries factor.
     */
    synchronized Duration next(LimitFactors machine) {
        final Duration now = next;
        final Duration twice = now.multipliedBy(2);
        next = twice.compareTo(LONGEST) < 0 ? twice : LONGEST;
        return machine.retryPause(now);
    }
}
