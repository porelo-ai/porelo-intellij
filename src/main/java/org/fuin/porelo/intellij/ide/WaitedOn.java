package org.fuin.porelo.intellij.ide;

import com.intellij.util.concurrency.AppExecutorUtil;
import java.time.Duration;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Says that a machine is waited on once a read of it has run for a while, unless it ended. */
final class WaitedOn implements AutoCloseable {

    /** Long enough that a machine that answers as usual is never said to be waited on. */
    private static final Duration AFTER = Duration.ofSeconds(3);

    private final Runnable say;

    private final ScheduledFuture<?> later;

    private boolean ended;

    /**
     * Starts with the read.
     *
     * @param say Says that the machine is waited on.
     */
    WaitedOn(Runnable say) {
        this.say = say;
        this.later =
                AppExecutorUtil.getAppScheduledExecutorService()
                        .schedule(this::due, AFTER.toMillis(), TimeUnit.MILLISECONDS);
    }

    // Said under the lock that ends it, so it never follows what the read came to.
    private synchronized void due() {
        if (!ended) {
            say.run();
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            ended = true;
        }
        later.cancel(false);
    }
}
