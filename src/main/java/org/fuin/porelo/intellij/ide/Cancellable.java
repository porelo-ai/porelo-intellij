package org.fuin.porelo.intellij.ide;

import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * Runs work in the background so that Cancel on its progress ends it: the work runs on a thread of
 * its own, which Cancel interrupts, and an interrupted git ends with the ssh it started.
 */
final class Cancellable {

    private static final Duration END = Duration.ofSeconds(5);

    private Cancellable() {}

    /**
     * Runs the work and gives its result, looking at Cancel every 100 ms while it runs.
     *
     * @param indicator The progress whose Cancel ends the work.
     * @param work The work.
     * @param <T> What the work gives.
     * @return What it gave.
     * @throws ProcessCanceledException If Cancel was pressed or the calling thread interrupted; the
     *     work was interrupted then, and has ended unless it took longer than 5 s to.
     */
    static <T> T run(ProgressIndicator indicator, Supplier<T> work) {
        final FutureTask<T> running = new FutureTask<>(work::get);
        final Thread worker = Thread.ofVirtual().start(running);
        while (true) {
            try {
                indicator.checkCanceled();
                return running.get(100, TimeUnit.MILLISECONDS);
            } catch (ProcessCanceledException ex) {
                running.cancel(true);
                awaitEnd(worker);
                throw ex;
            } catch (TimeoutException ex) {
                // Still running; Cancel is looked at again.
            } catch (InterruptedException ex) {
                running.cancel(true);
                Thread.currentThread().interrupt();
                awaitEnd(worker);
                throw new ProcessCanceledException(ex);
            } catch (ExecutionException ex) {
                if (ex.getCause() instanceof RuntimeException failed) {
                    throw failed;
                }
                throw new IllegalStateException(ex.getCause());
            }
        }
    }

    /**
     * Waits a bounded time for interrupted work to end, so what it started is ended and what it
     * wrote is taken back before the task says it ended; a fetch chosen again at once then finds
     * nothing of the cancelled one. The caller's interrupt is set aside for the wait and kept.
     */
    private static void awaitEnd(Thread worker) {
        boolean interrupted = Thread.interrupted();
        try {
            worker.join(END);
        } catch (InterruptedException ex) {
            interrupted = true;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
